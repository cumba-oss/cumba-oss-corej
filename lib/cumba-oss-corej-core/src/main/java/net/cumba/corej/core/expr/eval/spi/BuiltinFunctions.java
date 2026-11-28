package net.cumba.corej.core.expr.eval.spi;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.ArithmeticSemantics;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.IsoDateComponents;
import net.cumba.corej.core.exec.LibraryAnswerability;
import net.cumba.corej.core.exec.ScalarMetadataFunctions;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.expr.eval.CalendarDates;
import net.cumba.corej.core.expr.eval.CollectedDate;
import net.cumba.corej.core.expr.eval.CollectedDates;
import net.cumba.corej.core.expr.eval.ColumnTypeGate;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.DynamicColumnRead;
import net.cumba.corej.core.expr.eval.EvalFunction;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.FunctionProvider;
import net.cumba.corej.core.expr.eval.IsoDateBounds;
import net.cumba.corej.core.expr.eval.IsoDateComparison;
import net.cumba.corej.core.expr.eval.IsoDatePortion;
import net.cumba.corej.core.expr.eval.IsoDurationBounds;
import net.cumba.corej.core.expr.eval.ListVector;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.corej.core.expr.eval.TemporalPredicates;
import net.cumba.corej.core.expr.eval.TextFunctions;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.expr.typed.ExprType.ListOf;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.expr.typed.ExprType.Unknown;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The v1 built-in {@link FunctionProvider}, discovered via the project SPI
 * ({@code GenericServiceFactory}).
 *
 * <p>
 * Registers the canonical generic spellings (decision #14) with the legacy operator spellings kept
 * as accepted aliases, at their fixed arities:
 * </p>
 * <ul>
 * <li><b>Conversions and formatting</b> ({@code PLAN-dynamic-column-functions}, owner Q2/Q10):
 * {@code num}/{@code str}/{@code date}/{@code time} (registered; {@code num}/{@code date}/
 * {@code time} keep their compiler routing, which selects a comparison family), {@code printf} and
 * {@code lpad} ({@link TextFunctions}).</li>
 * <li><b>VALUE transforms</b>: {@code lower}, {@code upper}, {@code len} (integer length),
 * {@code colref} (the dynamic column read, {@link DynamicColumnRead}), and the native-only helpers
 * {@code abs}/{@code round}/{@code floor}/{@code ceil} (numeric), {@code trim}, {@code concat}
 * (arity 2/3), {@code coalesce} (arity 2/3), {@code substring} (arity 2/3, 1-based start),
 * {@code prefix}/{@code suffix} (arity 2 — the first/last n characters, the legacy
 * {@code prefix_*}/{@code suffix_*} comparison operand), and the ISO-8601 date-component extractors
 * {@code year}/{@code month}/{@code day} (LONG).</li>
 * <li><b>BOOLEAN predicates</b>: {@code empty} (missing or {@code ""}), {@code is_missing} (a
 * {@code MissingValue} only — register D50, owner 2026-10-05), {@code contains},
 * {@code starts_with}, {@code ends_with}, {@code equalsIgnoreCase}, {@code is_integer},
 * {@code is_valid_duration}, and the three-predicate calendar-validating date family
 * {@code is_valid_date}/ {@code is_complete_date}/{@code is_partial_date} plus the
 * date-portion-only {@code is_complete_date_part} (Fix #157). The negations are written
 * {@code not <name>(…)}; the aliases and negative twins (among them {@code invalid_date} and
 * {@code invalid_duration}) are retired ({@code RetiredSpellings},
 * {@code PLAN-language-retirements}).</li>
 * </ul>
 *
 * <p>
 * Not registered here (handled by the compiler as core, since they are not pure row-value
 * predicates): the comparison/membership/regex-match operators ({@code == != < > <= >= in =~ !~}),
 * the boolean combinators, the erased type-tag markers {@code date_part}/{@code time_part} (they
 * change comparison <i>dispatch</i> rather than transform a value), and
 * {@code exists}/{@code not_exists} (dataset/column existence facts that need the
 * {@link net.cumba.corej.core.exec.EvaluationContext} and the operand name, not its row values).
 * </p>
 *
 * <p>
 * <b>A missing input to a VALUE function is handed through as its own cell</b> (register D36 for
 * the string transforms, {@code PLAN-case-fold-missing-d36}; D85c / D86a for the non-string ones,
 * {@code PLAN-missing-identity-nonstring-functions}): {@code upper}/{@code lower}, {@code trim},
 * {@code normalize_space}, {@code prefix}/{@code suffix}, {@code substring}, {@code concat}, and
 * {@code len}, {@code char}, {@code abs}/{@code round}/{@code floor}/{@code ceil},
 * {@code year}/{@code month}/{@code day}, {@code earliest_possible}/{@code latest_possible},
 * {@code coalesce} (once every operand is skipped), {@code split_by} and {@code colref} answer the
 * input's {@link MissingValue} — identity kept ({@code .A} stays {@code .A}), several distinct
 * identities collapsing to {@code MIS} per D86a ({@link ArithmeticSemantics#combinedMissing} /
 * {@link ArithmeticSemantics#carrierCell}) — never {@code ""} and never a fresh {@code MIS}. The
 * identity is decided before any parse. An empty string is a present value (D34 #1): it stays
 * {@code ""} for a string transform, and a function with nothing to compute from it ({@code char},
 * {@code abs}, a date component, …) answers the computed {@code MIS},
 * {@link ScalarSemantics#computedMissing()} — never {@code null}. The boundary is
 * {@link TypedValue#missing()}, never the F3 {@code Vector.isMissing} fold. The untyped
 * {@link ComputedVector} carries an {@code IDataValue} row as a typed cell whatever its declared
 * type (the identity is read from the cell), which is what lets a LONG or DOUBLE producer return
 * the cell. ⚠ The two date extremes {@code earliest_date} / {@code latest_date}
 * ({@link net.cumba.corej.core.exec.ScalarDateExtremes}) follow the <b>extremes'</b> candidate rule
 * (SPEC §4(10)), not propagation: a missing argument is skipped and the other decides alone; only
 * when both are missing do they carry their identity (D85c / D86a).
 * </p>
 */
public final class BuiltinFunctions implements FunctionProvider
{

    /**
     * The definite kind of a computing producer with a numeric result
     * ({@code PLAN-corej-typed-number-carriers} TN-2: {@code len}, {@code count}, {@code char}, the
     * numeric transforms, the date components).
     */
    private static final ColumnTypeGate.Kind NUMERIC = ColumnTypeGate.Kind.NUMERIC;

    @Override
    public List<FunctionDescriptor> functions()
    {
        List<FunctionDescriptor> fns = new ArrayList<>();

        // -- VALUE transforms ------------------------------------------------
        // ⭐ Element-wise (PLAN-elementwise-list-functions §3.9, runbook W1a E4): the fold's
        // list form — a dataset-level list folded once, a per-row list element by element, now
        // also values([X, Y]) — is the descriptor's `liftingElementwise()` lift over the SCALAR
        // kernel
        // caseFold, so upper / lower and their aliases carry the flag the compiler, stage A and
        // the language surface read, instead of a name set (StageAChecker.CASE_FOLDS keeps only
        // its type-source meaning).
        EvalFunction lower = (run, args) -> caseFold(run.rowCount(), args.get(0), true);
        elementwise(fns, "lower", lower);
        EvalFunction upper = (run, args) -> caseFold(run.rowCount(), args.get(0), false);
        elementwise(fns, "upper", upper);
        EvalFunction len = (run, args) ->
        {
            Vector x = args.get(0);
            // ⭐ D13 / SPEC §4(4)'s len limb: a genuine MissingValue HAS NO LENGTH, so
            // len(«missing») is MISSING, not 0 — and it is THAT missing: the input's own cell is
            // handed through, so len(.A) is .A (D85c,
            // PLAN-missing-identity-nonstring-functions). len("") is still 0: an empty string is
            // a present value of length zero (D34 #1), and an ABSENT character column is all-""
            // (D76/D131a), so
            // `len(ABSENT) == 0` and `len(BLANK) == 0` are both TRUE and the EC-43
            // absent-equals-blank contract (D96a) holds. ⚠⚠ That equality is exactly what this
            // limb was BLOCKED on: while nameRefPlan minted ALL_MISSING for a character-expected
            // absent column, this change made `len(ABSENT) == 0` false while `len(BLANK) == 0`
            // stayed true. It is free only because D131a closed that half first.
            //
            // ⚑ Free on the authored corpus for a second, independent reason: 81 of the 88 `len(`
            // sites compare against a literal and NOT ONE is `== 0` or `!= 0`; every other literal
            // answers the same under "length 0" and under D34 #5's "a missing sorts low".
            //
            // PLAN-engine-gap-byte-length §5.1-5.2 (runbook W1b BL1, owner-ruled 2026-10-07):
            // unit="bytes" counts the value encoded in `encoding` — the written charset, or the
            // one the COMPILER resolved from the evaluated table's own Encoding metadata into
            // the encoding operand (ExprCompiler.tableEncodingOperand; a table without one, or
            // declaring MIXED, hands a missing operand and every row answers missing). The
            // kernel reads its arguments only — never the run context — so it stays pure for
            // the element-wise lift E5 flags it with in W2 (ElementwiseLiftRosterDriftTest).
            // unit="chars" (the default) counts Unicode CODE POINTS (runbook W2 BL2, owner Q3
            // "agree
            // to change and use code points"), as max_value_length always has: a supplementary-
            // plane character is one character, not its two UTF-16 units.
            boolean bytes = countsBytes(args.size() > 1 ? args.get(1) : null);
            Charset charset = bytes ? charsetOf(args.size() > 2 ? args.get(2) : null) : null;
            if (bytes && charset == null)
            {
                return ConstVector.computedMissing();
            }
            if (x.carriesCells())
            {
                // PLAN-engine-operand-carrier-allocation CC-2 (review L3): every carrier of x is a
                // cell carrier, so the row's cell and the identity decoded from it are what the
                // carrier lambda below reads — without a carrier per row
                return ComputedVector.ofKind(run.rowCount(), DataValueType.LONG, NUMERIC, null,
                        row ->
                        {
                            IDataValue cell = x.cell(row);
                            if (TypedValue.missingIdentityOf(cell) != null)
                            {
                                return cell;
                            }
                            String text = cell.getValueAsString();
                            return charset == null ? (long) text.codePointCount(0, text.length())
                                    : (long) text.getBytes(charset).length;
                        });
            }
            return ComputedVector.ofKind(run.rowCount(), DataValueType.LONG, NUMERIC, null, row ->
            {
                TypedValue tv = x.value(row);
                if (tv.missing() != null)
                {
                    return tv.cell();
                }
                String text = tv.cell().getValueAsString();
                return charset == null ? (long) text.codePointCount(0, text.length())
                        : (long) text.getBytes(charset).length;
            });
        };
        List<Parameter> lenParameters = List.of(p("x"), opt(UNIT_PARAMETER, Primitive.STRING),
                opt(ENCODING_PARAMETER, Primitive.STRING));
        // ⭐ Element-wise (runbook W2 E5, PLAN-elementwise-list-functions Q13): len lifts — the
        // per-element length of a list at x; count stays the list's cardinality.
        elementwise(fns, "len", lenParameters, len);
        // count(x): the number of ELEMENTS in a list-valued operand — 1 for a present
        // scalar, 0 for a missing one.
        //
        // ⛔⛔ This exists because `len` is STRING length and silently answers nonsense on a list.
        // Measured (Plan 2, review finding R-1): len(["Unique Subject Identifier"]) is
        // "[Unique Subject Identifier]".length() == 27, not 1 — so a `len(list) > 1` cardinality
        // test is true for EVERY non-empty list, and the rule built on it fired on data that
        // conformed. There was no list-cardinality function in the registry at all, and the one
        // rule that needed it was the only list-valued `len()` in the whole corpus, so there was
        // no precedent to inherit correctness from either. ⚑ Since runbook W2 E5 len LIFTS over a
        // list (owner Q13): len(["One Label"]) is [9], the per-element length — still a list, never
        // the cardinality, which is this function's.
        //
        // ⚑ An empty / missing cell counts 0, following ScalarSemantics.isMissing (the F3 fold):
        // cardinality, so a missing has no identity to keep here — unlike len, where len("") is 0
        // but len(«missing») is that missing (D85c). A present scalar counts 1.
        EvalFunction count = (run, args) ->
        {
            Vector x = args.get(0);
            if (x instanceof ListVector list)
            {
                // E9 (PLAN-elementwise-list-functions §3.8): a ListVector — values([X, Y]), a
                // lifted upper(values(…)) — is K members on every row (a missing member is a
                // member), so its cardinality is answered once, without materialising a row's list
                return ConstVector.of((long) list.size());
            }
            return ComputedVector.ofKind(run.rowCount(), DataValueType.LONG, NUMERIC, null, row ->
            {
                if (x.isMissing(row))
                {
                    return 0L;
                }
                TypedValue value = x.value(row);
                return value.missing() == null && value.present() instanceof Collection<?> c
                        ? (long) c.size()
                        : 1L;
            });
        };
        value(fns, "count", count);
        // normalize_space(x): trim, then collapse every internal run of whitespace to one space.
        //
        // ⛔ Review finding R-12 — the whitespace defence was ASYMMETRIC. The engine normalised the
        // labels it PUBLISHES with trim + internal-run collapse, while the rule could only `trim`
        // the dataset's label, because no collapse function existed. A dataset label with a doubled
        // internal space therefore raised a false ERROR against an identical published label. This
        // is the missing half, so both sides can apply exactly the same normalisation.
        elementwise(fns, "normalize_space", (run, args) ->
        {
            Vector x = args.get(0);
            // normalize_space(«missing») is that missing (D36, identity kept);
            // normalize_space("") = "" (D34 #1 — the boundary is TypedValue.missing(), not the F3
            // Vector.isMissing fold, which used to turn "" into MIS here).
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                TypedValue tv = x.value(row);
                return tv.missing() != null ? tv.cell()
                        : tv.cell().getValueAsString().strip().replaceAll("\\s+", " ");
            });
        });
        // rtrim(x): x without its TRAILING whitespace, leading and inner whitespace kept (rule
        // round 2026-11-SA, review RV-INT1 F1): the right-trim every loaded string gets from the
        // XPT reader, for a value whose reader keeps it (a Dataset-JSON label) - so an exact
        // comparison treats a trailing blank as noise and a leading blank as a difference, as the
        // owner's exact-label ruling (2026-11-28) and the loaded-string doctrine require.
        // rtrim(«missing») is that missing (D36, identity kept); rtrim("") = "" (D34 #1).
        elementwise(fns, "rtrim", (run, args) ->
        {
            Vector x = args.get(0);
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                TypedValue tv = x.value(row);
                return tv.missing() != null ? tv.cell()
                        : tv.cell().getValueAsString().stripTrailing();
            });
        });
        // char(x): the Unicode code point of the first character of x, as a LONG. A missing x ⇒
        // that missing (D85c, the input's own cell — char(.A) is .A); a present "" has no first
        // character ⇒ the computed MIS. Either way char(value()) <= 32 (the leading-space test)
        // does not fire on a blank on its own (numeric <= over a missing LHS yields no violation).
        elementwise(fns, "char", (run, args) ->
        {
            Vector x = args.get(0);
            return ComputedVector.ofKind(run.rowCount(), DataValueType.LONG, NUMERIC, null, row ->
            {
                // One carrier per row: every test below reads this tv's cell, never x again (a
                // ColumnVector builds a fresh carrier on each value(row) call).
                TypedValue tv = x.value(row);
                IDataValue cell = tv.cell();
                if (tv.missing() != null)
                {
                    return cell;
                }
                if (ScalarSemantics.isMissing(cell))
                {
                    return ScalarSemantics.computedMissing();
                }
                String s = cell.getValueAsString();
                return s.isEmpty() ? ScalarSemantics.computedMissing() : (long) s.codePointAt(0);
            });
        });

        // -- VALUE dynamic column read (colref) ------------------------------
        // colref(X): per row, the column X names (PLAN-dynamic-column-functions §2.3) — a bare
        // name on the evaluation table (the primary and its SUPP qualifiers), DS.X the merged
        // column (CDISC-CG0371 builds RDOMAIN.IDVAR for its Child parent), the cell typed, a list
        // of
        // names dereferenced element-wise (Q4), a present non-string first hop a computed missing
        // (Q7). ⚠ ExprCompiler dispatches colref through its own arm (colrefPlan), which knows the
        // CALL SITE and so the site's absent-column kind (Q14 (b)); this implementation is the
        // site-less entry a direct registry caller reaches, and resolves through the SAME
        // DynamicColumnRead with no site kind — only the resolved name's rule-wide expectation.
        // ⚠ Declared a ROW READER (FunctionDescriptor.readingRows): a literal colref("X") has no
        // column operand, so the level calculus would otherwise read it DATASET and broadcast
        // row 0's cell to every row — the row_max shape of XCUT H1. Stage A types colref RECORD
        // in its own arm; DomainScan and the hand-over contract read this flag.
        // ⭐ x is a NAME SLOT (PLAN-string-literal-prefix-rewrite S2): colref("--SEQ") names a
        // column, so the bind-time specialiser rewrites it (and a list literal's members, S4).
        fns.add(new FunctionDescriptor("colref", List.of(p("x").asNameSlot()), FunctionKind.VALUE,
                (run, args) -> DynamicColumnRead.vector(run, args.get(0), false, false))
                        .readingRows());

        // -- VALUE per-row list of named columns (values) ----------------------
        // values([X, Y]): per row, the list of the named columns' cells in input order
        // (PLAN-elementwise-list-functions §3.2, owner Q14, runbook W1a E1) — a missing cell stays
        // at its position as its own missing (DCF Q4), an absent column reads as its type default
        // (D34 #3/#4). Its argument is a list of column NAMES — a bare name, a `--` name, a
        // qualified DS.X — never values: `colref` reads the column whose name a CELL holds,
        // `values` the columns the rule names. ⚠ ExprCompiler dispatches values through its own
        // arm (valuesPlan): each written element compiles through operandPlan (the read a bare
        // operand takes), a `$` member or a computed expression of names is spliced through the
        // one GroupSplice (`values($keys)` ≡ `values([$keys])`, C5) and the K element vectors are
        // held in a ListVector (Q10, the fast form). This implementation is the site-less entry a
        // direct registry caller reaches: a vector of names, dereferenced through the same
        // DynamicColumnRead as colref(list).
        // ⚠ Declared a ROW READER (FunctionDescriptor.readingRows): values($keys) has no column
        // operand, so the level calculus would otherwise read it DATASET and broadcast row 0's
        // list to every row (the XCUT H1 shape colref records). Stage A types it RECORD through
        // the same flag; DomainScan and the hand-over contract read it.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.GroupSplice.VALUES_CALL,
                List.of(p(net.cumba.corej.core.exec.GroupSplice.VALUES_PARAMETER,
                        new ListOf(Primitive.COLUMN_REFERENCE))),
                FunctionKind.VALUE,
                (run, args) -> DynamicColumnRead.vector(run, args.get(0), false, false))
                        .readingRows());

        // -- VALUE column-set selector (PLAN-dynamic-column-functions §2.4, owner Q5/Q11/Q12) --
        // find_vars("<entry>"): the column NAMES one Requirements.Variables entry selects —
        // template / glob / DS./regex/ / literal, one parser and one matcher with that surface.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.FindVars.NAME,
                // ⭐ entry is a NAME SLOT: its template / glob / literal entries are specialised
                // (D93c); a /regex/ entry is kept by the specialiser itself (SPEC §7.2 item 6).
                List.of(p("entry", Primitive.STRING).asNameSlot()), FunctionKind.VALUE,
                // ExprCompiler dispatches find_vars through its own arm, which knows whether the
                // argument is a string LITERAL; a direct registry caller passes a vector only,
                // so a broadcast one is taken as the literal it almost always is.
                (run, args) -> net.cumba.corej.core.exec.FindVars.evaluate(run, args.get(0),
                        args.get(0) instanceof ConstVector)));

        // -- VALUE conversions (PLAN-dynamic-column-functions §2.1, owner Q10) ----------------
        // num / str / date / time are REGISTERED functions: each has a descriptor, so each is in
        // the roster and the generated function reference. num / date / time keep their compiler
        // routing (ExprCompiler.family / numTag select the comparison family) and their one
        // evaluation each (Primitives.numConversion; the interpretive ISO identity of
        // ExprCompiler.isoConversion), which the compiler arm and this implementation share.
        // ⭐ Element-wise (runbook W2 E5, owner Q2): each conversion lifts over a list at x. The
        // compiler's conversion arm (ExprCompiler.operandPlan) calls num's LIFTED function when
        // its operand is not statically scalar; date / time are the interpretive identity, so
        // their list is already converted element by element — the flag carries the list typing
        // (Stage A's temporal arm) and the list routing (isListValuedFunctionCall).
        elementwise(fns, "num",
                (run, args) -> Primitives.numConversion(args.get(0), run.rowCount()));
        // ⭐ format= (PLAN-corej-engine-cdash-dates-scenarios C-2, DS-Q1 (a)): the collected-date
        // reader. The compiler arm compiles the keyword form itself and only where its consumer
        // reads the value object (ExprCompiler.collectedPlan); this body serves the registry's
        // own paths with the same reader (CollectedDates.convert), so the two cannot drift.
        elementwise(fns, "date",
                List.of(p("x"), opt(CollectedDates.FORMAT_PARAMETER, Primitive.STRING)),
                (run, args) -> args.size() > 1 && args.get(1) != null ? collected(run, args, "date")
                        : ExprCompiler.isoConversion(args.get(0), "date()"));
        elementwise(fns, "time",
                List.of(p("x"), opt(CollectedDates.FORMAT_PARAMETER, Primitive.STRING)),
                (run, args) -> args.size() > 1 && args.get(1) != null ? collected(run, args, "time")
                        : ExprCompiler.isoConversion(args.get(0), "time()"));
        // -- the duration family (PLAN-engine-gap-dur-order §5, runbook W1b DO) --------------
        // duration(x): the comparison marker / conversion (Q2) — interpretive like date(): the
        // carrier is the ISO text verbatim, read by the family's hull (IsoDurationBounds: months
        // and years as ranges, Q1). ExprCompiler compiles the written marker to the identity
        // itself; this body serves the registry's own paths.
        value(fns, "duration", (run, args) -> args.get(0));
        // duration_between(start, end): the duration hull between two ISO instants (Q4) — each
        // instant its own hull, complete or partial (R5 B-M2), so the range
        // [lower(end) - upper(start), upper(end) - lower(start)], rendered as the family's
        // lower/upper carrier (a point where both are at second precision). Compared through the
        // duration family from either side (D6).
        // date_from_parts(year, month, day) (PLAN-corej-engine-cdash-dates-scenarios P2, DS-Q1
        // (a)): a CDASH date collected in three fields read into the collected reader's carrier
        // (CollectedDates.fromParts); compiled only where its consumer reads a CollectedDate
        // (ExprCompiler.admittedPlan), the run's unknown-part tokens read from its context
        value(fns, CollectedDates.DATE_FROM_PARTS, List.of(p("year"), p("month"), p("day")),
                (run, args) -> CollectedDates.fromParts(args.get(0), args.get(1), args.get(2),
                        run.ctx().getCollectedDateTokens(), run.rowCount()));
        value(fns, "duration_between", List.of(p("start"), p("end")),
                (run, args) -> durationBetween(run.rowCount(), args.get(0), args.get(1)));
        elementwise(fns, TextFunctions.STR,
                (run, args) -> TextFunctions.str(run.rowCount(), args.get(0)));

        // -- VALUE formatting (PLAN-dynamic-column-functions §2.2, owner Q2) -------------------
        // printf(format, args…): Locale.ROOT, %s %d %f %e %x %% only; the format is a string
        // literal and every static check is a compiler load error (ExprCompiler's static-string
        // seam). lpad(x, width, fill=" "): left-pad, never truncate.
        fns.add(new FunctionDescriptor(TextFunctions.PRINTF,
                List.of(p("format", Primitive.STRING),
                        Parameter.collector("args", new ListOf(Unknown.UNKNOWN))),
                FunctionKind.VALUE, (run, args) -> TextFunctions.printf(run.rowCount(), args.get(0),
                        args.subList(1, args.size()))));
        // put(x, format) / putn(x, format) (PLAN-feature-engine-language EL3, owner 2026-10-31:
        // the SAS names, printf's vocabulary for now): one conversion and no other text, checked
        // at load (TextFunctions.validatePutCall); element-wise over x like str / lpad (EL3-P2)
        fns.add(new FunctionDescriptor(TextFunctions.PUT,
                List.of(p("x"), p("format", Primitive.STRING)), FunctionKind.VALUE,
                (run, args) -> TextFunctions.put(run.rowCount(), args.get(0), args.get(1)))
                        .liftingElementwise());
        fns.add(new FunctionDescriptor(TextFunctions.PUTN,
                List.of(p("x"), p("format", Primitive.STRING)), FunctionKind.VALUE,
                (run, args) -> TextFunctions.put(run.rowCount(), args.get(0), args.get(1)))
                        .liftingElementwise());
        fns.add(new FunctionDescriptor(TextFunctions.LPAD,
                List.of(p("x"), p("width", Primitive.NUMBER), opt("fill", Primitive.STRING)),
                FunctionKind.VALUE, (run, args) -> TextFunctions.lpad(run.rowCount(), args.get(0),
                        args.get(1), args.get(2))).liftingElementwise());

        // -- VALUE current-variable accessors (varname / value) -------------
        // varname(): the NAME of the "current variable" — the per-column cursor the metadata /
        // value-with-metadata paths set on the EvaluationContext (variables["variable_name"]). It
        // is
        // a broadcast scalar (one value per variable, constant across rows), so it mirrors the
        // standalone variable_name operand exactly (Expr.Ref("variable_name") resolves the same
        // cursor). Missing cursor ⇒ null.
        fns.add(new FunctionDescriptor("varname", List.of(), FunctionKind.VALUE, (run, _) ->
        {
            Object name = run.ctx().resolveVariable("variable_name");
            // NF §1: no cursor is the computed missing
            return name == null ? ConstVector.computedMissing() : ConstVector.of(name);
        }));
        // (record_count() — the primary table's row count, the dataset-level fact the retired
        // legacy dataset fold read — is the ungrouped, unfiltered branch of the compiler-dispatched
        // record_count since runbook W6: CompilerDispatchedCalls / RecordCount.)
        // value(): the per-row VALUE of the "current variable" — the cells of the column named by
        // the cursor (variables["variable_name"]). Mirrors the legacy variable_value operand, which
        // the retired CheckConditionOptimizer.bindVariableValue rewrote to the current column. A
        // missing cursor ⇒ a broadcast null (MIS — no variable is named). A cursor naming a column
        // the table lacks (a Define-universe ItemDef the data does not carry) ⇒ the shared marker
        // ColumnTypedAbsence.ABSENT_CURSOR_COLUMN — itself the all-MIS broadcast — which the
        // compiler's value() arm resolves to the call site's use-derived default
        // (PLAN-column-typed-function-absent-type A5: MIS where numeric-expected, "" otherwise).
        fns.add(new FunctionDescriptor("value", List.of(), FunctionKind.VALUE, (run, _) ->
        {
            EvaluationContext ctx = run.ctx();
            Object cursor = ctx.resolveVariable("variable_name");
            if (!(cursor instanceof String colName) || colName.isEmpty())
            {
                return ConstVector.computedMissing();
            }
            DataTableMeta meta = ctx.getTable().getMetaData();
            int idx = meta.getColumnIndex(colName);
            if (idx < 0)
            {
                return net.cumba.corej.core.exec.ColumnTypedAbsence.ABSENT_CURSOR_COLUMN;
            }
            return new ColumnVector(null, ctx.getTable().getColumn(idx),
                    meta.getColumn(idx).getType());
        }));

        // -- VALUE numeric helpers (native-only; no legacy operator) ---------
        // A missing input ⇒ that missing (its own cell, D85c: abs(.A) is .A); a present
        // non-numeric input ⇒ the computed MIS. abs preserves fractions (DOUBLE);
        // round/floor/ceil yield an integral LONG. round is half-up toward +∞ (Math.round).
        elementwise(fns, "abs", (run, args) -> numericValue(run.rowCount(), args.get(0),
                DataValueType.DOUBLE, Math::abs));
        elementwise(fns, "round", (run, args) -> numericValue(run.rowCount(), args.get(0),
                DataValueType.LONG, Math::round));
        elementwise(fns, "floor", (run, args) -> numericValue(run.rowCount(), args.get(0),
                DataValueType.LONG, Math::floor));
        elementwise(fns, "ceil", (run, args) -> numericValue(run.rowCount(), args.get(0),
                DataValueType.LONG, Math::ceil));

        // -- VALUE string / null helpers (native-only) -----------------------
        elementwise(fns, "trim", (run, args) ->
        {
            Vector x = args.get(0);
            // trim(«missing») is that missing (D36, identity kept); trim("") = "" (D34 #1).
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                TypedValue tv = x.value(row);
                return tv.missing() != null ? tv.cell() : tv.cell().getValueAsString().strip();
            });
        });
        // concat(a, b[, c]): string concatenation. A missing operand makes the result missing
        // (register D36 names concat: one missing part poisons the result), with the identity
        // combined per D86a — one distinct identity ⇒ that identity, two or more ⇒ MIS. A present
        // "" contributes nothing, and an ABSENT char column is "" (D34 #3), so an absent operand
        // still contributes nothing. coalesce(a, b[, c]): the first
        // operand that is neither missing nor "" — resolved — else, once every operand is
        // skipped, D86a over the operands that are genuinely missing (see coalesce(Vector…)).
        // ⚠ Vector.isMissing is
        // empty()'s scalar predicate (DataValueSupport.isEmptyOrMissing), so an absent char
        // column, which folds to "" (D34 #3), is skipped and the next operand is consulted; a
        // numeric 0 is a real value and is kept (PLAN-coalesce-empty-semantics, design A, owner
        // 2026-09-25; pinned by CoalesceEmptySemanticsTest). ⭐ Phase 6b (D19a/D59): the former
        // arity-2/arity-3 overloads are ONE descriptor with an optional third parameter — an
        // absent `c` is byte-identical to the retired arity-2 registration.
        fns.add(new FunctionDescriptor("concat", List.of(p("a"), p("b"), opt("c", Unknown.UNKNOWN)),
                FunctionKind.VALUE, (run, args) ->
                {
                    Vector a = args.get(0);
                    Vector b = args.get(1);
                    Vector c = args.get(2);
                    return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
                    {
                        TypedValue ta = a.value(row);
                        TypedValue tb = b.value(row);
                        TypedValue tc = c == null ? null : c.value(row);
                        MissingValue missing = ArithmeticSemantics.combinedMissing(ta, tb, tc);
                        if (missing != null)
                        {
                            return ArithmeticSemantics.carrierCell(missing, ta, tb, tc);
                        }
                        String s = ta.cell().getValueAsString() + tb.cell().getValueAsString();
                        return tc == null ? s : s + tc.cell().getValueAsString();
                    });
                }));
        fns.add(new FunctionDescriptor("coalesce",
                List.of(p("a"), p("b"), opt("c", Unknown.UNKNOWN)), FunctionKind.VALUE,
                (run, args) ->
                {
                    Vector a = args.get(0);
                    Vector b = args.get(1);
                    Vector c = args.get(2);
                    // TN-2 (M3): a selector — declared the operands' common type, a definite
                    // kind only when every operand's kind agrees, blank when every operand is
                    return ComputedVector.ofKind(run.rowCount(), selectedType(a, b, c),
                            agreedKind(a, b, c), () -> allBlank(a, b, c),
                            row -> coalesce(a, b, c, row));
                }));

        // -- VALUE substring (native-only; 1-based start, SAS/CDISC convention) ---
        // substring(x, start): the suffix of x beginning at the 1-based character position `start`.
        // substring(x, start, length): at most `length` characters from that position. A missing
        // operand (x, start or length) makes the result that missing, identity combined per D86a
        // (D36; one distinct identity ⇒ that identity, two or more ⇒ MIS); a non-integral start
        // (or length) or a start < 1 yield the computed missing MIS. A start beyond x's length
        // yields the empty slice "" (SVY OQ2's sibling ruling SVY OQ1, 2026-10-16), and so does a
        // length <= 0; a length running past the end of x is clamped to x's end (no exception).
        fns.add(new FunctionDescriptor("substring",
                List.of(p("x"), p("start", Primitive.NUMBER), opt("length", Primitive.NUMBER)),
                FunctionKind.VALUE, (run, args) ->
                {
                    Vector x = args.get(0);
                    Vector start = args.get(1);
                    Vector length = args.get(2);
                    // Gate hoisted to vector construction (a function of the VECTOR, not of a
                    // row): a missing x takes the D36 early return before start/length are read,
                    // so a per-row gate would let a Char start/length column pass on data where
                    // x is missing on every row.
                    ColumnTypeGate.requireNumericRead(start, "a numeric function operand");
                    ColumnTypeGate.requireNumericRead(length, "a numeric function operand");
                    return new ComputedVector(run.rowCount(), DataValueType.STRING,
                            row -> substring(x, start, length, row));
                }).liftingElementwise());

        // -- VALUE delimiter split (T9; native-only) -------------------------
        // split_by(x, delimiter): the per-row token LIST produced by splitting x on the literal
        // delimiter, keeping trailing empty tokens — mirroring the Python reference engine's
        // split_by operation (pandas Series.str.split, which keeps trailing empties). Each row's
        // cell is a List<String>, so a list-consuming operator (the per-row not contains_all token
        // branch) reads it element-wise. The delimiter is a broadcast literal (2nd positional arg).
        // A missing x yields that missing, its own cell — a scalar, not a list (D85c; no tokens ⇒
        // no violation); a present "" the one-token list [""] (SVY OQ2). Populated rows are the
        // only ones a split rule targets (its not empty Precondition gates blanks). This is the
        // native
        // lowering of a split_by OPERATION (the retired inliner): coreJ never had a SPLIT_BY
        // operation
        // because a broadcast operation cannot carry a per-row-varying list.
        fns.add(new FunctionDescriptor("split_by",
                List.of(p("x"), p("delimiter", Primitive.STRING)), FunctionKind.VALUE,
                (run, args) ->
                {
                    Vector x = args.get(0);
                    String delimiter = constString(args.get(1));
                    return new ComputedVector(run.rowCount(), DataValueType.STRING,
                            row -> splitBy(x, delimiter, row));
                }));

        // -- VALUE composite key (T3; native-only) ---------------------------
        // tuple(c1, c2, ...): the current row's composite key as a List<Object> cell of key
        // components (one per argument column: a present character cell's text, a present
        // numeric cell's exact value as a Primitives.NumberMember — P1b, so a numeric key never
        // meets a character one and a rule converts with str(AESEQ) — a missing cell as its
        // Primitives.MissingMember identity, a present blank as ""). Used as the left operand of
        // the
        // composite cross-dataset membership `tuple(c1, c2) [not] in distinct([c1, c2],
        // domain="D")`
        // — the row fires when its tuple is (not) a member of the reference dataset's distinct
        // row-tuple set built by the list-target `distinct` operation. ⭐ Phase 6b (D59/D91): the
        // per-arity registrations (2..6, with 4..6 never used) are ONE descriptor whose trailing
        // collector parameter is the `list<column-reference>` composite key — `tuple(A, B, …)`
        // stays spellable as §1.5's sugar, and the two-column minimum is the leading required
        // parameter. The component rules match evalDistinctTuples so a row tuple and a reference
        // tuple compare List-equal.
        fns.add(new FunctionDescriptor("tuple",
                List.of(p("c1", Primitive.COLUMN_REFERENCE), p("c2", Primitive.COLUMN_REFERENCE),
                        Parameter.collector("columns", new ListOf(Primitive.COLUMN_REFERENCE))),
                FunctionKind.VALUE, (run, args) -> new ComputedVector(run.rowCount(),
                        DataValueType.STRING, row -> tupleKey(args, row))));

        // -- VALUE ISO-8601 date-component extraction (native-only) ----------
        // year(x) / month(x) / day(x): the requested component of an ISO-8601 date as a LONG. A
        // leading `YYYY[-MM[-DD]]` prefix is parsed (any `T…` time part and anything after the day
        // is ignored). A missing value yields that missing (its own cell, D85c: year(.A) is .A);
        // a present "" / unparseable value, or a value that does not carry the requested
        // component, yields the computed MIS — e.g. year("2024")=2024, month("2024")=missing,
        // day("2024-03")=missing, year("2024-03-15T08:00")=2024. The components are NOT
        // calendar-validated here (use is_valid_date for that); a syntactically well-formed but
        // impossible value such as "2024-13" still yields month=13.
        elementwise(fns, "year", (run, args) -> dateComponent(run.rowCount(), args.get(0), 0));
        elementwise(fns, "month", (run, args) -> dateComponent(run.rowCount(), args.get(0), 1));
        elementwise(fns, "day", (run, args) -> dateComponent(run.rowCount(), args.get(0), 2));

        // -- BOOLEAN range (native-only) -------------------------------------
        // between(x, lo, hi): fires where x is numeric and lo <= x <= hi (inclusive). lo/hi may be
        // literals or per-row columns; a missing/non-numeric x, lo, or hi never fires.
        bool(fns, "between", List.of(p("x", Primitive.NUMBER), p("lo", Primitive.NUMBER),
                p("hi", Primitive.NUMBER)), (run, args) ->
                {
                    Vector x = args.get(0);
                    Vector lo = args.get(1);
                    Vector hi = args.get(2);
                    // ⭐ Gate hoisted out of numeric(): ColumnTypeGate.requireNumericRead is a pure
                    // function of the VECTOR, so asking it per row asked the same question rowCount
                    // times
                    // to get the same answer. Raised here, before the loop, so an operand of the
                    // wrong
                    // declared type still errors the rule exactly as before — just once.
                    ColumnTypeGate.requireNumericRead(x, "a numeric function operand");
                    ColumnTypeGate.requireNumericRead(lo, "a numeric function operand");
                    ColumnTypeGate.requireNumericRead(hi, "a numeric function operand");
                    BitSet result = new BitSet(run.rowCount());
                    for (int row = 0; row < run.rowCount(); row++)
                    {
                        Double xv = numeric(x, row);
                        Double lov = numeric(lo, row);
                        Double hiv = numeric(hi, row);
                        if (xv != null && lov != null && hiv != null && xv >= lov && xv <= hiv)
                        {
                            result.set(row);
                        }
                    }
                    return result;
                });

        // -- BOOLEAN presence ------------------------------------------------
        EvalFunction empty = (run, args) -> Primitives.empty(args.get(0), run.rowCount());
        bool(fns, "empty", List.of(p("x")), empty);
        // D50 (owner 2026-10-05): is_missing is for missing, empty for missing or "" — no alias.
        bool(fns, "is_missing", List.of(p("x")),
                (run, args) -> Primitives.isMissing(args.get(0), run.rowCount()));

        // -- BOOLEAN library skip-gate (§9.C) --------------------------------
        // library_available(): true iff a Library MetadataProvider is configured AND — Fix #369 —
        // its CDISC Library could actually be consulted. The degraded arm matters because the
        // paired available(<op>) term is only injected when the check does more than test
        // emptiness (RulePackageLoader.testsOnlyEmptiness); for an emptiness-only check
        // library_available() IS the whole gate, and a degraded provider would otherwise pass it
        // and let the rule evaluate against the empty result it exists to prevent.
        // available(<call>): true iff the (broadcast) result is usable — not an empty (unresolved)
        // list. A capability-carrying function's unusable answer is not caught here: it passes
        // through the gate and the runner SKIPs the rule with the provider's reason
        // (PLAN-corej-engine-cdash-metadata X-1). Injected into a rule's Precondition so an inline
        // provider call SKIPS the rule (rather than passing) when the provider cannot answer.
        bool(fns, "library_available", List.of(), (run, _) -> allRows(run.rowCount(),
                LibraryAnswerability.libraryAnswerable(run.ctx().getLibraryProvider())));
        // define_available() (PLAN-engine-gap-define-presence §4, runbook W1b DP1a; owner-ruled
        // 2026-10-07): true iff a Define-XML was SUPPLIED to the run — also one that failed to
        // parse (Q2: supplied is supplied; the parse failure is DP1b's study-level ERROR), false
        // otherwise. Authorable (Q4), a study-level fact (StudyRuleClassifier), a run constant
        // folded like library_available() (BroadcastFold.isLibraryGateCall). It declares NO
        // provider need, so the rule that reports the absence is never SKIPPED for it. It reads
        // the presence FACT, never `getDefineProvider() != null`: on a parse failure the provider
        // is the datatable fallback or null, and both say nothing about "supplied".
        bool(fns, "define_available", List.of(), (run, _) -> allRows(run.rowCount(),
                run.ctx().getDefinePresence() != net.cumba.corej.core.exec.DefinePresence.ABSENT));
        bool(fns, "available", List.of(p("x")),
                (run, args) -> allRows(run.rowCount(), resultAvailable(args.get(0).value(0))));
        // T1: dictionary_available(<type>): true iff a dictionary of the named type is loaded into
        // the runtime dictionary provider. Injected as a Precondition gate for every inline
        // dictionary-backed call (a registry function declaring the DICTIONARY capability,
        // injectInlineOperationGates) so the rule SKIPs (rather than false-passes) when no
        // dictionary of that type is supplied.
        bool(fns, "dictionary_available", List.of(p("type", Primitive.STRING)),
                (run, args) -> allRows(run.rowCount(),
                        run.ctx().getDictionaryProvider() != null && run.ctx()
                                .getDictionaryProvider().isAvailable(constString(args.get(0)))));

        // -- VALUE list: the CT attributes of the CT packages the rows name (wave 0) ------------
        // get_codelist_attributes(TSVCDREF, TSVCDVER, ct_attribute="Term CCODE") — the list-valued
        // exemplar of PLAN-binding-expressions (CDISC-CG0288), ported from the retired operation.
        // Target `name` only (runbook R6), the version column its second positional, ct_attribute a
        // string keyword. An AGGREGATE (one list for the dataset, broadcast) carrying the LIBRARY
        // provider capability: no provider / no usable answer ⇒ the rule SKIPs, never PASSes.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.CodelistAttributes.NAME,
                List.of(p("name"), p("version"), p("ct_attribute", Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.CodelistAttributes::evaluate)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.LIBRARY)
                        .aggregating());

        // -- VALUE study day (wave 1) -----------------------------------------
        // dy(--DTC, DM.RFSTDTC) — the SDTM study day, ported from the retired DY operation. Both
        // parameters are COLUMN references (a quoted "RFSTDTC" is a STRING literal and fails to
        // compile — R1): the record's date, and the reference date read through the rule's
        // declared join. The reference is REQUIRED: the operation's RFSTDTC default hid a
        // hard-coded DM read that disagreed with the Check on a duplicated DM.USUBJID.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.StudyDay.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE),
                        p("reference", Primitive.COLUMN_REFERENCE)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.StudyDay::evaluate));
        // date_diff_days(--DTC, min_date(SJSTDTC, domain=SJ, group=[USUBJID, RPHASE])) — the days
        // from a reference date to the record's date, ported from the retired DATE_DIFF_DAYS
        // operation (runbook W2b). `name` is a COLUMN reference (R1: a quoted name fails to
        // compile); `reference` is any per-row VALUE — a column, a joined DATASET.COLUMN, or a
        // named aggregation (min_date / max_date), which replaces the operation's Mode 2
        // (domain= / group= / reference_extreme). No offset parameter: an offset is arithmetic.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.DateDiffDays.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE), p("reference")), FunctionKind.VALUE,
                net.cumba.corej.core.exec.DateDiffDays::evaluate));

        // -- BOOLEAN external-dictionary functions (wave 1) -------------------
        // valid_external_dictionary_code_term_pair(TSVALCD, TSVAL, external_dictionary_type="unii")
        // and valid_external_dictionary_hierarchy(--HLT, --SOC, external_dictionary_type="meddra"):
        // two COLUMN references (a quoted name fails to compile — R1), the dictionary type a
        // required STRING literal, case_sensitive optional. Both declare the DICTIONARY provider
        // capability keyed on the type parameter (D-W1-3), which is what makes the no-dictionary
        // SKIP gate, the injected inline gate and the forecast see them. Both publish a
        // LevelScoped function: on MedDRA the compiler binds the levels the two columns name
        // (W2 DI1; the pair since PLAN-meddra-code-term-pairs: --PTCD / --DECOD).
        List<Parameter> pairParams = List.of(p("name", Primitive.COLUMN_REFERENCE),
                p("external_dictionary_term_variable", Primitive.COLUMN_REFERENCE),
                p(net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER, Primitive.STRING),
                opt("case_sensitive", Primitive.BOOLEAN));
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.DictionaryFunctions.CODE_TERM_PAIR,
                pairParams, FunctionKind.BOOLEAN,
                net.cumba.corej.core.exec.DictionaryFunctions.CODE_TERM_PAIR_FUNCTION)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.dictionary(
                                net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER)));
        List<Parameter> hierarchyParams = List.of(p("name", Primitive.COLUMN_REFERENCE),
                p("dictionary_parent", Primitive.COLUMN_REFERENCE),
                p(net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER, Primitive.STRING),
                opt("case_sensitive", Primitive.BOOLEAN));
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.DictionaryFunctions.HIERARCHY,
                hierarchyParams, FunctionKind.BOOLEAN,
                net.cumba.corej.core.exec.DictionaryFunctions.HIERARCHY_FUNCTION)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.dictionary(
                                net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER)));

        // -- BOOLEAN / VALUE per-row functions (wave 3, PLAN-per-row-functions) ---------------
        // valid_external_dictionary_value / _code(--DECOD, external_dictionary_type="meddra",
        // dictionary_term_type="PT", case_sensitive=false): ONE implementation under both authored
        // names (runbook R6), the value a COLUMN reference, the type and the level required STRING
        // literals (a non-literal level is a load error — ExprCompiler's literal seam), the
        // DICTIONARY
        // capability keyed on the type exactly as the wave-1 pair declares it (D-W1-3).
        for (String membership : List.of(net.cumba.corej.core.exec.DictionaryFunctions.VALUE,
                net.cumba.corej.core.exec.DictionaryFunctions.CODE))
        {
            fns.add(new FunctionDescriptor(membership,
                    List.of(p("name", Primitive.COLUMN_REFERENCE),
                            p(net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER,
                                    Primitive.STRING),
                            p(net.cumba.corej.core.exec.DictionaryFunctions.LEVEL_PARAMETER,
                                    Primitive.STRING),
                            opt("case_sensitive", Primitive.BOOLEAN)),
                    FunctionKind.BOOLEAN,
                    (run, args) -> net.cumba.corej.core.exec.DictionaryFunctions.termMembership(run,
                            args, membership)).withProvider(
                                    net.cumba.corej.core.expr.eval.ProviderNeed.dictionary(
                                            net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER)));
        }
        // dictionary_has_decode(CMTRT, external_dictionary_type="whodrug") — decode presence.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.DictionaryFunctions.HAS_DECODE,
                List.of(p("name", Primitive.COLUMN_REFERENCE),
                        p(net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER,
                                Primitive.STRING),
                        opt("case_sensitive", Primitive.BOOLEAN)),
                FunctionKind.BOOLEAN, net.cumba.corej.core.exec.DictionaryFunctions::hasDecode)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.dictionary(
                                net.cumba.corej.core.exec.DictionaryFunctions.TYPE_PARAMETER)));
        // interval_uncertainty_precision_mismatch(--DTC, delimiter="/") — CDISC-SEND-0070.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.IntervalPrecision.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE), opt("delimiter", Primitive.STRING)),
                FunctionKind.BOOLEAN, net.cumba.corej.core.exec.IntervalPrecision::evaluate));
        // referenced_domain_class(RDOMAIN) — the Library class of the domain each record names; the
        // column is REQUIRED (the operation's RDOMAIN default is not carried), LIBRARY capability.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ReferencedDomainClass.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE)), FunctionKind.VALUE,
                net.cumba.corej.core.exec.ReferencedDomainClass::evaluate)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.LIBRARY));
        // referenced_dataset_variables(RDOMAIN) — the variable names of the dataset each record
        // names, per row (runbook W7, PLAN-distinct-function D-W7-6: the retired
        // distinct(IDVAR, value_is_reference=true), whose target was never read); the column is
        // REQUIRED and explicit. No provider: the study's own datasets are read through the run's
        // resolver, never the Library.
        // qualifiers=true (runbook W1b VA, V3) adds the SUPP companions' QNAM values — a literal
        // boolean, read once per call (ListOperandLevel.PER_CALL_PARAMETERS).
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ReferencedDatasetVariables.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE), opt(
                        net.cumba.corej.core.exec.ReferencedDatasetVariables.QUALIFIERS_PARAMETER,
                        Primitive.BOOLEAN)),
                FunctionKind.VALUE,
                net.cumba.corej.core.exec.ReferencedDatasetVariables::evaluate));
        // row_max(name_pattern="^TR(0[1-9]|[1-9][0-9])EDT$") — the per-row maximum over the
        // columns the static regex names (R6: no target; a non-literal or invalid pattern is a
        // load error — ExprCompiler's literal seam). A ROW READER: its only operand is the static
        // pattern, so without the flag the level calculus classified it dataset-level and a
        // `$trxx_max` binding handed row 0's maximum to every row (combined review XCUT H1).
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.RowMax.NAME,
                List.of(p(net.cumba.corej.core.exec.RowMax.PATTERN_PARAMETER, Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.RowMax::evaluate).readingRows());

        // -- VALUE lists: the dataset-level list functions (wave 4, PLAN-list-functions) ---------
        // Each answers ONE list for the dataset in W0's list shape (a ConstVector holding the List)
        // and is therefore an AGGREGATE; the provider-backed ones carry the LIBRARY / DEFINE
        // capability (no provider ⇒ the rule SKIPs before any row is read). Every callable keeps
        // its own empty / unusable arm — see each class. R6: none declares a target parameter.
        registerListFunctions(fns);

        // -- VALUE scalars: the dataset-level scalar / metadata functions (wave 4b) ------------
        // One value for the dataset — a Boolean, a text, a count, a metadata value, or one
        // per-variable map — and therefore each an AGGREGATE; the two Library-backed ones carry the
        // LIBRARY capability. Every argument is a static string / integer literal (the compile seam
        // holds it so, D-W4b-6).
        registerScalarFunctions(fns);

        // -- BOOLEAN substring -----------------------------------------------
        // PLAN-corej-case-insensitive-compare CI-Q5 (a) / CI-Q6 (a): case_sensitive=false compares
        // both sides under the upper fold without a folded copy (CaseFold) — the answer
        // f(upper(x), upper(value)) gives; read once per call
        // (ListOperandLevel.PER_CALL_PARAMETERS)
        bool(fns, "contains",
                List.of(p("x"), p("value"),
                        opt(net.cumba.corej.core.expr.eval.CaseFold.CASE_SENSITIVE_PARAMETER,
                                Primitive.BOOLEAN)),
                (run, args) -> Primitives.contains(args.get(0), args.get(1), run.rowCount(),
                        caseInsensitive(args, 2, run.rowCount())));
        bool(fns, "starts_with",
                List.of(p("x"), p("value"),
                        opt(net.cumba.corej.core.expr.eval.CaseFold.CASE_SENSITIVE_PARAMETER,
                                Primitive.BOOLEAN)),
                (run, args) -> Primitives.startsWith(args.get(0), args.get(1), run.rowCount(),
                        caseInsensitive(args, 2, run.rowCount())));
        bool(fns, "ends_with",
                List.of(p("x"), p("value"),
                        opt(net.cumba.corej.core.expr.eval.CaseFold.CASE_SENSITIVE_PARAMETER,
                                Primitive.BOOLEAN)),
                (run, args) -> Primitives.endsWith(args.get(0), args.get(1), run.rowCount(),
                        caseInsensitive(args, 2, run.rowCount())));
        // contains_any(x, list) — PLAN-engine-gap-list-elementwise §6.1 Q1 (b), runbook W1b LE1′:
        // x contains any element of list as a substring; contains' kernel per element, its edges
        // (Primitives.containsAny). A plain boolean, NOT element-wise: x is a string (a list there
        // is stage A's PARAMETER_TYPE, never contains' membership arm) and list a list of strings
        // (dataset-level or per row; a scalar is PARAMETER_TYPE). Negation: not contains_any(…).
        bool(fns, "contains_any",
                List.of(p("x", Primitive.STRING), p("list", new ListOf(Primitive.STRING)),
                        opt(net.cumba.corej.core.expr.eval.CaseFold.CASE_SENSITIVE_PARAMETER,
                                Primitive.BOOLEAN)),
                (run, args) -> Primitives.containsAny(args.get(0), args.get(1), run.rowCount(),
                        caseInsensitive(args, 2, run.rowCount())));

        // -- the ordered-list functions (PLAN-engine-gap-row-ordinal R2 / R4 / R6, runbook W1b
        // RO; coordinator D11): ordinary registry functions over vectors — a per-row list
        // (sequence's output) and a dataset-level list alike
        // (net.cumba.corej.core.exec.OrderedLists)
        List<Parameter> twoLists = List.of(p("a", new ListOf(Unknown.UNKNOWN)),
                p("b", new ListOf(Unknown.UNKNOWN)));
        bool(fns, "is_prefix_of", twoLists, (run, args) -> net.cumba.corej.core.exec.OrderedLists
                .isPrefixOf(args.get(0), args.get(1), run.rowCount()));
        bool(fns, "is_increasing", List.of(p("list", new ListOf(Unknown.UNKNOWN))),
                (run, args) -> net.cumba.corej.core.exec.OrderedLists.isIncreasing(args.get(0),
                        run.rowCount()));
        value(fns, "collapse_runs", List.of(p("list", new ListOf(Unknown.UNKNOWN))),
                (run, args) -> net.cumba.corej.core.exec.OrderedLists.collapseRuns(args.get(0),
                        run.rowCount()));

        // -- BOOLEAN case-insensitive equality -------------------------------
        bool(fns, "equalsIgnoreCase", List.of(p("a"), p("b")), (run, args) -> Primitives
                .equality(args.get(0), args.get(1), run.rowCount(), false, true, false, false));

        // -- BOOLEAN label template (PLAN-library-template-label-resolution, D6 (b)) ----------
        // matches_label_template(label, template): the label conforms to the resolved library
        // label template (label_template("LIBRARY")) — fixed text exactly, `...` any text, a
        // {phrase} somewhere in the label, `Imput.` ≡ `Imputation`. Two STRING parameters (stage A
        // PARAMETER_TYPE: a non-string argument is a load error); a missing operand ⇒ false, as
        // contains. Pure: it reads only its two argument Vectors (DatasetExpressionCache).
        bool(fns, "matches_label_template",
                List.of(p("label", Primitive.STRING), p("template", Primitive.STRING)),
                (run, args) -> Primitives.matchesLabelTemplate(args.get(0), args.get(1),
                        run.rowCount()));

        // -- VALUE affix substrings (prefix / suffix) -------------------------
        // prefix(x, n) / suffix(x, n): the first/last n characters of x, raised from the legacy
        // prefix_/suffix_(not_)equal_to / _is_(not_)contained_by comparison leaves. Semantics
        // affix extraction: a value shorter than n (or a non-positive / non-integral n) yields
        // the WHOLE string; a missing x or a missing n yields that missing, identity combined per
        // D86a (D36; see affixValue).
        fns.add(new FunctionDescriptor("prefix", List.of(p("x"), p("n", Primitive.NUMBER)),
                FunctionKind.VALUE,
                (run, args) -> affixValue(run.rowCount(), args.get(0), args.get(1), true))
                        .liftingElementwise());
        fns.add(new FunctionDescriptor("suffix", List.of(p("x"), p("n", Primitive.NUMBER)),
                FunctionKind.VALUE,
                (run, args) -> affixValue(run.rowCount(), args.get(0), args.get(1), false))
                        .liftingElementwise());

        // -- BOOLEAN integer -------------------------------------------------
        predicate(fns, "is_integer", List.of(p("x")),
                (run, args) -> Primitives.isInteger(args.get(0), run.rowCount()));

        // -- BOOLEAN numeric -------------------------------------------------
        // is_numeric(x): the cell is a number, or its text parses as a finite one
        // (Double.parseDouble minus the JDK-only forms — surrounding blanks, f/d suffix, hex float;
        // owner rulings 2026-09-14 and GS4 (b) 2026-10-23, Primitives.isNumericCell); the negated
        // form is written `not is_numeric(X)`, so no is_not_numeric is registered.
        predicate(fns, "is_numeric", List.of(p("x")),
                (run, args) -> Primitives.isNumeric(args.get(0), run.rowCount(), false));

        // -- BOOLEAN valid test code / variable name -------------------------
        // is_valid_testcd(x): findings-domain test code — first char [A-Za-z_], rest
        // [A-Za-z0-9_], length 1..8 (mixed case). is_valid_name(x): SAS/CDISC variable name —
        // first char [A-Z_], rest [A-Z0-9_], length 1..8 (uppercase only). Both are hand-rolled
        // scans (no regex); a missing/"" cell does not fire (so `not is_valid_*` fires on a blank,
        // matching the legacy not_matches_regex).
        predicate(fns, "is_valid_testcd", List.of(p("x")),
                (run, args) -> Primitives.isValidTestcd(args.get(0), run.rowCount()));
        predicate(fns, "is_valid_name", List.of(p("x")),
                (run, args) -> Primitives.isValidName(args.get(0), run.rowCount()));

        // -- BOOLEAN has-letter / has-digit ----------------------------------
        // has_alpha(x): contains >= 1 ASCII letter [A-Za-z]. has_digit(x): contains >= 1 ASCII
        // digit [0-9]. Both mirror the legacy unanchored matches_regex ".*[a-zA-Z].*" / ".*[0-9].*"
        // a missing/"" cell does not fire. (No shipped rule authors either as of 2026-09-19 —
        // the sole consumer went with the CORE family; the twin authors a regex instead.)
        predicate(fns, "has_alpha", List.of(p("x")),
                (run, args) -> Primitives.hasAlpha(args.get(0), run.rowCount()));
        predicate(fns, "has_digit", List.of(p("x")),
                (run, args) -> Primitives.hasDigit(args.get(0), run.rowCount()));

        // -- BOOLEAN duration ------------------------------------------------
        // is_valid_duration(x[, negative=]): a present ISO 8601 duration; negative=true admits the
        // signed grammar too. PLAN-language-retirements Q10: default false — the fixed reading
        // until then, so no existing call moves (a); a literal or a dataset-level condition in
        // place (b, ListOperandLevel.PER_CALL_PARAMETERS — the per-call boolean flags' one rule,
        // BF-Q1 (a)). Its negation is the retired invalid_duration(x, negative=B) at both values
        // (F13; invalid_duration defaulted to negative=true): a missing or "" cell is no valid
        // duration either way (durationMatch("") is null).
        predicate(fns, "is_valid_duration",
                List.of(p("x"), opt(NEGATIVE_PARAMETER, Primitive.BOOLEAN)), (run, args) ->
                {
                    boolean allowNegative = negativeFlag(args.get(1), run.rowCount());
                    return Primitives.stringPredicate(args.get(0), run.rowCount(),
                            s -> !ScalarSemantics.isInvalidDuration(s, allowNegative));
                });

        // -- BOOLEAN date validity (calendar-validating, decision #4) --------
        // ⭐ format= reads x as a collected date first (C-2, DS-D1): ISO text then answers as ISO
        // text does, and a CollectedDate answers by its state — UNREADABLE neither valid, complete
        // nor partial; FULLY_UNKNOWN valid and partial, never complete (DS-Q4 (ii-a)). So
        // is_partial_date(X, format=F) == is_partial_date(date(X, format=F)) for every value.
        predicate(fns, "is_valid_date", collectedDateParameters(), (run, args) -> datePredicate(run,
                args, "is_valid_date", CalendarDates::isValidDate, CollectedDate::valid));
        predicate(fns, "is_complete_date", collectedDateParameters(),
                (run, args) -> datePredicate(run, args, "is_complete_date",
                        CalendarDates::isCompleteDate, _ -> false));
        predicate(fns, "is_partial_date", collectedDateParameters(),
                (run, args) -> datePredicate(run, args, "is_partial_date",
                        CalendarDates::isPartialDate, CollectedDate::partial));
        // (invalid_date, calendar-validating and firing on a missing / blank cell, is retired:
        // not is_valid_date(x) is the same answer — is_valid_date is false on a missing value —
        // PLAN-language-retirements F12.)
        // is_complete_date_part(x) — Fix #157. Judges ONLY the date portion (SDTMIG §4.4.4), so a
        // truncated time ("2020-01-01T10") is complete here while is_complete_date rejects it and
        // is_partial_date fires on it. The date portion is the leading YYYY-MM-DD — an interval is
        // judged by its start — and, for a duration before an end ("PT2H/2003-12-15T10:00"), the
        // computed start's local day when every consistent start falls on one day (IsoDatePortion,
        // PLAN-corej-iso-forms-date-portion DP-Q1 (b)). A missing/"" cell folds to "" (not a
        // complete date part), so
        // `not is_complete_date_part(x)` fires on a blank — as is_integer, NOT the
        // is_complete_date/is_partial_date pair (which is deliberately non-exhaustive: an invalid
        // date is neither).
        predicate(fns, "is_complete_date_part", List.of(p("x", Primitive.STRING)),
                (run, args) -> Primitives.isCompleteDatePart(args.get(0), run.rowCount()));

        // -- VALUE date hull bounds (earliest_possible / latest_possible) -----
        // Q16's escape hatch. A `date_*` comparison means "definitely" — it quantifies over EVERY
        // candidate of a partial operand — which is the safe default but not always the reading an
        // author wants. These two expose the bounds themselves, so the loose readings become
        // expressible per rule instead of being engine policy:
        //
        // date(latest_possible(A)) >= earliest_possible(B) possibly on-or-after
        // date(earliest_possible(A)) <= latest_possible(B) possibly on-or-before
        //
        // ⚠⚠ The comparison over the bounds MUST carry the date() tag: untagged, it compiles to
        // the numeric-only plain comparison and never fires on an ISO string (measured through
        // RuleRunner — HullBoundsBareOperandProbeTest, plan C phase 5b step 0). And the tagged
        // bound spelling is NOT a respelling of the default ∀ reading: bounds are rendered at
        // each value's own precision and re-enter the complete-vs-complete fast path, which
        // over-fires >=/<= at partial-vs-timed boundary days where the default's pair-common
        // hull clipping stays silent (probe row R7). "Definitely" is spelled date(A) >= B —
        // exactly the operator itself — never through these builtins.
        // ⚠⚠ Builtins, not operations: an operation value is broadcast to every row and cannot
        // carry a per-row-varying result, and a bound is per-row by construction. The precedent is
        // exact — prefix/suffix/is_complete_date/is_complete_date_part are all per-cell date
        // builtins.
        // A cell that cannot be positioned (blank, junk, calendar-impossible, year-masked) yields
        // the computed MISSING rather than a saturated sentinel: "the earliest date this could be"
        // has no answer, and 9999-12-31 is a real clinical value that must never be manufactured.
        // A missing cell yields that missing, its own cell (D85c: earliest_possible(.A) is .A).
        fns.add(new FunctionDescriptor("earliest_possible", List.of(p("x")), FunctionKind.VALUE,
                (run, args) -> hullBound(run.rowCount(), args.get(0), false)).liftingElementwise());
        fns.add(new FunctionDescriptor("latest_possible", List.of(p("x")), FunctionKind.VALUE,
                (run, args) -> hullBound(run.rowCount(), args.get(0), true)).liftingElementwise());

        // -- VALUE two-value date extremes (earliest_date / latest_date) -----
        // PLAN-scalar-date-extremes (SDE D1 the names, S1–S7 the contract): the earlier / later of
        // two dates with exactly min_date / max_date's semantics over a two-cell block — EC-51's
        // candidate rule (a missing or blank argument is skipped; both missing carry their
        // identity) and EC-46's determinability, one accumulator (ScalarDateExtremes). DATE in,
        // DATE out (S3): a string literal argument is a PARAMETER_TYPE finding — ARMED since
        // PLAN-stage-a-parameter-type-arming, so the rule fails to load: write date("…").
        // The winning CELL is handed back; unequal argument types declare STRING and are NOT
        // refused (a number never wins — IsoDateBounds.isDetermined needs a calendar-complete
        // core), and a numeric COLUMN argument is a stage-B fact (D10): stage A types a column
        // as unknown, so it is observed at evaluation as D55's date(NUM) is (observe-only).
        // Two dates, positional or by name, and one optional keyword ties (a literal of
        // {hull, precise}, ExprCompiler.STATIC_STRING_VOCABULARIES — PLAN-date-extreme-precision-
        // tie DT4 (b) / T9); no missing_values= (S8).
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ScalarDateExtremes.EARLIEST,
                List.of(p("a", Primitive.DATE), p("b", Primitive.DATE),
                        opt(net.cumba.corej.core.exec.GroupedAggregate.TIES_PARAMETER,
                                Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.ScalarDateExtremes::earliest));
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ScalarDateExtremes.LATEST,
                List.of(p("a", Primitive.DATE), p("b", Primitive.DATE),
                        opt(net.cumba.corej.core.exec.GroupedAggregate.TIES_PARAMETER,
                                Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.ScalarDateExtremes::latest));

        // -- BOOLEAN interval predicates (SPEC §5.3, D27 — phase 3b) ---------
        // Container-first, matching contains(haystack, needle). date_overlaps is by construction
        // the negation of the date operator's `!=`, so `not date_overlaps(A, B)` IS today's `!=`
        // — the identity Review 0's 21 KEEP decisions rest on; see TemporalPredicates for the
        // three stated consequences (an unpositionable operand overlaps NOTHING since H1b —
        // `A != junk` is true, so `not date_overlaps(A, junk)` fires; a missing operand overlaps
        // nothing; and contains reaches the same false by its own guard). A null second
        // operand (an unresolvable reference) yields the empty verdict, exactly as the compiled
        // comparison's null-plan short-circuit does.
        bool(fns, "date_contains", List.of(p("outer", Primitive.DATE), p("inner", Primitive.DATE)),
                (run, args) -> args.get(1) == null ? new BitSet()
                        : TemporalPredicates.dateContains(args.get(0), args.get(1),
                                run.rowCount()));
        bool(fns, "date_overlaps", List.of(p("a", Primitive.DATE), p("b", Primitive.DATE)),
                (run, args) -> args.get(1) == null ? new BitSet()
                        : TemporalPredicates.dateOverlaps(args.get(0), args.get(1),
                                run.rowCount()));
        bool(fns, "time_contains", List.of(p("outer", Primitive.TIME), p("inner", Primitive.TIME)),
                (run, args) -> args.get(1) == null ? new BitSet()
                        : TemporalPredicates.timeContains(args.get(0), args.get(1),
                                run.rowCount()));
        bool(fns, "time_overlaps", List.of(p("a", Primitive.TIME), p("b", Primitive.TIME)),
                (run, args) -> args.get(1) == null ? new BitSet()
                        : TemporalPredicates.timeOverlaps(args.get(0), args.get(1),
                                run.rowCount()));

        return fns;
    }


    /**
     * Per-row numeric transform: parses {@code x} as a double and applies {@code op}. A missing
     * cell yields that missing — its own cell, identity kept (D85c: {@code abs(.A)} is {@code .A})
     * — decided before the parse; a present {@code ""} or non-numeric cell yields the computed
     * {@code MIS} ({@link ScalarSemantics#computedMissing()}). Used by {@code abs}/{@code round}/
     * {@code floor}/{@code ceil} (the LONG ones round the {@code op} result to an integral value
     * via the vector's declared type). ⚠ {@link #numeric} itself is untouched: {@code between} and
     * {@link #integral} (the {@code substring} / {@code prefix} length) read its F3 fold.
     */
    private static ComputedVector numericValue(int rowCount, Vector x, DataValueType type,
            java.util.function.DoubleUnaryOperator op)
    {
        // Gate hoisted out of numeric() — pure in the vector, so once is enough. ⚠ Raised at plan
        // construction rather than on first row access, which is strictly earlier and therefore
        // still cannot let a mistyped operand through.
        ColumnTypeGate.requireNumericRead(x, "a numeric function operand");
        return ComputedVector.ofKind(rowCount, type, NUMERIC, null, row ->
        {
            TypedValue tv = x.value(row);
            if (tv.missing() != null)
            {
                return tv.cell();
            }
            Double d = numeric(tv);
            if (d == null)
            {
                return ScalarSemantics.computedMissing();
            }
            double result = op.applyAsDouble(d);
            if (type == DataValueType.LONG)
            {
                return (long) result; // autoboxes to Long
            }
            return result; // autoboxes to Double
        });
    }


    /**
     * The numeric value of {@code x} at {@code row}, or {@code null} when missing / non-numeric.
     * Phase 3 (R3/R4, PLAN-column-type-conformance): every numeric read of a function operand runs
     * the column-type gate first — a resolved {@code Char} column ({@code abs(X)},
     * {@code between(X, lo, hi)}, a {@code substring}/{@code prefix}/{@code suffix} length arg)
     * errors instead of silently yielding all-missing; the authoring is {@code num(X)}. Literals,
     * computed values, {@code num()} conversions and the {@code value()} cursor pass.
     */
    private static @Nullable Double numeric(Vector x, int row)
    {
        if (x.isMissing(row))
        {
            return null;
        }
        double d = x.asDouble(row);
        return Double.isNaN(d) ? null : d;
    }


    /**
     * {@link #numeric(Vector, int)} over a carrier the caller already holds: the same F3 fold and
     * {@code NaN} test on {@code tv}'s cell, so a per-row caller that has read {@code value(row)}
     * once does not build the carrier again (a {@code ColumnVector} allocates one per call).
     */
    private static @Nullable Double numeric(TypedValue tv)
    {
        IDataValue cell = tv.cell();
        if (ScalarSemantics.isMissing(cell))
        {
            return null;
        }
        double d = cell.getValueAsDouble();
        return Double.isNaN(d) ? null : d;
    }


    /**
     * Per-row {@code split_by(x, delimiter)}: the token list from splitting {@code x} on the
     * <em>literal</em> {@code delimiter} (quoted so it is never a regex), keeping trailing empty
     * tokens — bit-for-bit pandas {@code Series.str.split(delimiter)} (Python reference engine). A
     * missing {@code x} yields that missing — its own cell, a scalar, never a list (D85c;
     * {@code FINDINGS-unowned-residuals} I1's missing half), which the operators treat as no tokens
     * ⇒ no violation. A present {@code ""} is a present string with no delimiter in it, so it is
     * the one-token list {@code [""]} — tokens = delimiters + 1, the function's own rule
     * ({@code SVY OQ2}, owner 2026-10-16: <i>"agree to a: [""]"</i>; until then the computed
     * {@code MIS}). ⚠ A {@code [""]} list used as a <b>needle</b> list ({@code contains_any})
     * matches every present subject ({@code "".contains("")}, D13 / D96c): a rule that means "no
     * tokens ⇒ no finding" guards the split with {@code not empty(…)}, as every corpus site does.
     * An empty delimiter yields the single-element list {@code [x]}. A returned list is immutable
     * and never contains {@code null} (splitting produces strings only).
     */
    private static Object splitBy(Vector x, String delimiter, int row)
    {
        TypedValue tv = x.value(row);
        IDataValue cell = tv.cell();
        if (tv.missing() != null)
        {
            return cell;
        }
        String s = cell.getValueAsString();
        if (delimiter.isEmpty())
        {
            return List.of(s);
        }
        return List.of(s.split(Pattern.quote(delimiter), -1));
    }


    /**
     * Per-row {@code tuple(c1, c2, ...)}: the row's composite key as an immutable
     * {@code List<Object>} of key components (one per argument, never {@code null}): a present
     * cell's text, a missing cell as its {@link Primitives.MissingMember} identity (D11 / D34
     * #5-2), a present blank as {@code ""}. The rules match the retired executor's
     * {@code evalDistinctTuples} so a row tuple and a reference tuple compare {@link List#equals
     * List-equal} in the composite membership branch (T3).
     */
    private static List<Object> tupleKey(List<Vector> args, int row)
    {
        List<Object> key = new ArrayList<>(args.size());
        for (Vector arg : args)
        {
            // A MissingValue component keeps its identity (D11 / D34 #5-2 / NVE §4.4) as a
            // MissingMember, exactly as evalDistinctTuples builds the reference side; only a
            // present blank folds to "". An ABSENT column arrives already folded to its type
            // default by the operand plan ("" for character, the all-missing constant — i.e.
            // MIS — for a numeric expectation), the same rule evalDistinctTuples applies. A
            // present NUMERIC component is its exact value (PLAN-in-cell-member-exact-value P1b,
            // CM-1 (b'): a NumberMember, keyed as a GroupKey keys it), as Distinct's tuple set
            // builds it — never its rendering; str(AESEQ) is the authored text conversion.
            IDataValue cell = arg.value(row).cell();
            MissingValue m = TypedValue.missingIdentityOf(cell);
            if (m != null)
            {
                key.add(new Primitives.MissingMember(m));
                continue;
            }
            Primitives.NumberMember number = Primitives.NumberMember.of(cell);
            key.add(number != null ? number : arg.isMissing(row) ? "" : arg.asString(row));
        }
        return java.util.Collections.unmodifiableList(key);
    }


    /** The parameters of the three date predicates: {@code x} and the collected {@code format=}. */
    private static List<Parameter> collectedDateParameters()
    {
        return List.of(p("x", Primitive.STRING),
                opt(CollectedDates.FORMAT_PARAMETER, Primitive.STRING));
    }


    /**
     * The registry body of {@code date(x, format=…)} / {@code time(x, format=…)}: the collected
     * reader over {@code x}, the run's unknown-part tokens read from its context (DS-D13).
     */
    private static Vector collected(net.cumba.corej.core.expr.eval.EvalRun run, List<Vector> args,
            String function)
    {
        return CollectedDates.convert(args.get(0),
                CollectedDates.requireFormat(function, formatLiteral(args.get(1))),
                run.ctx().getCollectedDateTokens(), run.rowCount(), function);
    }


    /** The text of a broadcast {@code format=} argument, or {@code null} for a computed one. */
    private static @Nullable String formatLiteral(Vector format)
    {
        return format instanceof ConstVector c && c.typed().missing() == null
                ? c.typed().cell().getValueAsString()
                : null;
    }


    /**
     * A date predicate over {@code x} — read through the collected reader first when the call
     * carries {@code format=} — answering a {@link CollectedDate} by its state and anything else by
     * the ISO reading; a missing or blank value never fires.
     */
    private static BitSet datePredicate(net.cumba.corej.core.expr.eval.EvalRun run,
            List<Vector> args, String function, java.util.function.Predicate<String> iso,
            java.util.function.Predicate<CollectedDate> collected)
    {
        Vector x = args.size() > 1 && args.get(1) != null ? collected(run, args, function)
                : args.get(0);
        return Primitives.collectedDatePredicate(x, run.rowCount(), iso, collected);
    }


    /**
     * Per-row {@code earliest_possible(x)} / {@code latest_possible(x)}: the earliest / latest
     * instant the cell could denote, rendered at the cell's own precision but never coarser than a
     * whole day, or missing when the cell cannot be positioned on the calendar.
     *
     * <p>
     * Rendering at the value's own precision is what keeps the explicit spelling agreeing with the
     * default operator: a complete {@code 2026-01-17} yields {@code 2026-01-17} from <em>both</em>
     * bounds, so {@code earliest_possible(A) >= latest_possible(B)} still answers true for two
     * equal complete dates.
     * </p>
     *
     * <p>
     * A missing cell yields that missing, its own cell (D85c); a present {@code ""} or a cell that
     * cannot be positioned yields the computed {@code MIS}, never {@code null}.
     * </p>
     */
    private static ComputedVector hullBound(int rowCount, Vector x, boolean high)
    {
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tv = x.value(row);
            IDataValue cell = tv.cell();
            if (tv.missing() != null)
            {
                return cell;
            }
            // DS-D16: a collected value with no ISO text has no bound (CollectedDate)
            String bound = ScalarSemantics.isMissing(cell) || CollectedDate.of(cell) != null ? null
                    : IsoDateComparison.bound(cell.getValueAsString(), high);
            return bound != null ? bound : ScalarSemantics.computedMissing();
        });
    }


    /**
     * Per-row {@code earliest_possible(x)} / {@code latest_possible(x)} over a {@code duration(…)}
     * operand (runbook W1b DO, Q6): the hull's end as a point duration
     * ({@link IsoDurationBounds#lower} / {@link IsoDurationBounds#upper} — {@code P1M} bounds as
     * {@code P28D} / {@code P31D}), or the computed {@code MIS} where the cell is no duration; a
     * missing cell yields that missing, its own cell (D85c). Routed by {@code ExprCompiler} on the
     * written marker — the registry's own {@code hullBound} reads a date.
     *
     * @param rowCount
     *            the run's row count
     * @param x
     *            the marked operand's vector
     * @param high
     *            {@code true} for the upper bound
     * @param carrier
     *            whether the operand is {@code duration_between}'s own result, whose
     *            {@code lower/upper} carrier positions (runbook W1b fold, R5 B-L1; a data cell
     *            spelled so is no duration)
     * @return the per-row bound
     */
    public static ComputedVector durationHullBound(int rowCount, Vector x, boolean high,
            boolean carrier)
    {
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tv = x.value(row);
            IDataValue cell = tv.cell();
            if (tv.missing() != null)
            {
                return cell;
            }
            IsoDurationBounds.Hull hull = ScalarSemantics.isMissing(cell) ? null
                    : IsoDurationBounds.hull(cell.getValueAsString(), carrier);
            if (hull == null)
            {
                return ScalarSemantics.computedMissing();
            }
            return IsoDurationBounds.render(high ? hull.upper() : hull.lower());
        });
    }


    /**
     * Per-row {@code duration_between(start, end)} (runbook W1b DO, Q4): the duration from
     * {@code start} to {@code end} as the family's carrier — the hull
     * {@code [lower(end) - upper(start), upper(end) - lower(start)]} of the two instants' own hulls
     * ({@link IsoDateBounds}), rendered {@code lower/upper}, a point ({@code P1DT12H},
     * {@code -P2D}) only where both instants are at second precision. ⭐ Two COMPLETE instants take
     * their hulls too (dur-order §5 Q4, "each instant's own hull"; runbook W1b fold, R5 B-M2): a
     * day-precision date spans its day, so {@code 2020-01-01} to {@code 2020-01-02T10:00} is
     * {@code [PT10H1S, P1DT10H59S]}, which holds {@code PT34H} — never the coarser-precision point
     * {@code P1D}, which made {@code !=} fire where the difference is not definite. A missing
     * operand yields that missing (identity combined per D86a); a blank or unpositionable instant
     * the computed {@code MIS}.
     */
    private static ComputedVector durationBetween(int rowCount, Vector start, Vector end)
    {
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue ts = start.value(row);
            TypedValue te = end.value(row);
            MissingValue missing = ArithmeticSemantics.combinedMissing(ts, te, null);
            if (missing != null)
            {
                return ArithmeticSemantics.carrierCell(missing, ts, te, null);
            }
            if (ScalarSemantics.isMissing(ts.cell()) || ScalarSemantics.isMissing(te.cell()))
            {
                return ScalarSemantics.computedMissing();
            }
            String carrier = durationBetween(ts.cell().getValueAsString(),
                    te.cell().getValueAsString());
            return carrier != null ? carrier : ScalarSemantics.computedMissing();
        });
    }


    /** The carrier of the duration from {@code start} to {@code end}, or {@code null}. */
    static @Nullable String durationBetween(String start, String end)
    {
        if (!IsoDateBounds.canPosition(start) || !IsoDateBounds.canPosition(end))
        {
            return null;
        }
        // canPosition(s) is lower(s) != null, and lower and upper are null together
        // (IsoDateBounds.hullOf); a bound is rendered yyyy-MM-ddTHH:mm:ss from a calendar-valid
        // core, so it always parses (CJ-2 C114)
        double lowerStart = epochSeconds(
                Objects.requireNonNull(IsoDateBounds.lower(start), BOUNDS));
        double upperStart = epochSeconds(
                Objects.requireNonNull(IsoDateBounds.upper(start), BOUNDS));
        double lowerEnd = epochSeconds(Objects.requireNonNull(IsoDateBounds.lower(end), BOUNDS));
        double upperEnd = epochSeconds(Objects.requireNonNull(IsoDateBounds.upper(end), BOUNDS));
        return IsoDurationBounds.renderHull(lowerEnd - upperStart, upperEnd - lowerStart);
    }


    /**
     * The epoch seconds of a positioned {@link IsoDateBounds} bound ({@code yyyy-MM-ddTHH:mm:ss},
     * UTC).
     */
    private static double epochSeconds(String bound)
    {
        return java.time.LocalDateTime.parse(bound).toEpochSecond(java.time.ZoneOffset.UTC);
    }

    /** The assertion of {@link #durationBetween}: a positioned value has both its bounds. */
    private static final String BOUNDS = "a positioned value has its bounds";

    /**
     * Per-row {@code prefix(x, n)} / {@code suffix(x, n)}: the first/last {@code n} characters of
     * {@code x}, with the affix-extraction edge semantics (shorter-than-n / non-positive /
     * non-integral n ⇒ whole string). A missing {@code x} or a missing {@code n} ⇒ that missing,
     * the operand's own cell handed through (D36, identity combined per D86a);
     * {@code prefix("", n)} is {@code ""} (D34 #1).
     */
    private static ComputedVector affixValue(int rowCount, Vector x, Vector n, boolean isPrefix)
    {
        // Gate at vector construction, as between/numericValue do: a missing x takes the D36
        // early return before n is read, so a gate reached only per row (integral() has none
        // since B5 review MED-1) would let a Char n column pass wherever x is missing on every row.
        ColumnTypeGate.requireNumericRead(n, "a numeric function operand");
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tx = x.value(row);
            TypedValue tn = n.value(row);
            MissingValue missing = ArithmeticSemantics.combinedMissing(tx, tn, null);
            if (missing != null)
            {
                return ArithmeticSemantics.carrierCell(missing, tx, tn, null);
            }
            Integer len = integral(n, row);
            String s = tx.cell().getValueAsString();
            return isPrefix ? Primitives.extractPrefix(s, len) : Primitives.extractSuffix(s, len);
        });
    }


    /**
     * Per-row {@code substring} with a 1-based {@code start} (SAS/CDISC convention) and an optional
     * {@code length}. A missing operand — {@code x}, {@code start} or {@code length} — yields the
     * cell of {@link ArithmeticSemantics#carrierCell} for its
     * {@link ArithmeticSemantics#combinedMissing} identity (D36 with the D86a identity rule), as
     * the operand's own cell. Returns {@link ScalarSemantics#computedMissing()} (the computed
     * missing, {@code MIS}) when a present {@code start} is non-integral / {@code < 1}, or a
     * present {@code length} is non-integral — the error-shaped answers to an authoring error —
     * never {@code null}, so every missing row is an {@code IDataValue} and every present one a
     * {@code String}. A present {@code start} <b>past the end</b> of {@code x} yields the empty
     * slice, the present {@code ""} ({@code SVY OQ1}, owner 2026-10-16: <i>"I would go with "" as
     * proposed"</i> — until then the computed {@code MIS}), so {@code substring("", 1)} and
     * {@code substring("abc", 4)} are {@code ""} and {@code == ""} / {@code !=} decide on them. A
     * {@code length <= 0} yields the empty string too; a {@code length} running past the end of
     * {@code x} is clamped. Order of the judgements (B5 T1): missing operands → {@code start}
     * non-integral / {@code < 1} ⇒ {@code MIS} → {@code length} non-integral ⇒ {@code MIS} (judged
     * <em>before</em> the bounds, so {@code substring("abc", 4, 1.5)} stays {@code MIS}) → past the
     * end or {@code length <= 0} ⇒ {@code ""} → the clamped slice.
     */
    private static Object substring(Vector x, Vector start, @Nullable Vector length, int row)
    {
        TypedValue tx = x.value(row);
        TypedValue tstart = start.value(row);
        TypedValue tlen = length == null ? null : length.value(row);
        MissingValue missing = ArithmeticSemantics.combinedMissing(tx, tstart, tlen);
        if (missing != null)
        {
            return ArithmeticSemantics.carrierCell(missing, tx, tstart, tlen);
        }
        Integer startIdx = integral(start, row);
        if (startIdx == null || startIdx < 1)
        {
            return ScalarSemantics.computedMissing();
        }
        Integer len = length == null ? null : integral(length, row);
        if (length != null && len == null)
        {
            return ScalarSemantics.computedMissing(); // a non-integral length, wherever start is
        }
        String s = tx.cell().getValueAsString();
        int from = startIdx - 1; // 1-based -> 0-based
        if (from >= s.length() || (len != null && len <= 0))
        {
            return ""; // SVY OQ1: the empty slice — a start past the end, or nothing to take
        }
        if (len == null)
        {
            return s.substring(from);
        }
        int to = Math.min(s.length(), from + len); // clamp past-the-end length
        return s.substring(from, to);
    }


    /**
     * The integral value of {@code v} at {@code row}, or {@code null} when missing, non-numeric, or
     * not an exact integer.
     */
    private static @Nullable Integer integral(Vector v, int row)
    {
        // ⚠ integral() is itself per-row; its callers (affixValue, the substring descriptor) gate
        // the operand ONCE at vector construction — the gate is a function of the vector, not of
        // a row — and a new caller must do the same. A per-row "belt-and-braces" gate stood here
        // until B5 review MED-1: on a Char length column of "" cells (present values, blank to
        // the gate) its blank scan re-walked the column for every row — n scans of n cells.
        Double d = numeric(v, row);
        if (d == null || Double.compare(d, Math.rint(d)) != 0 || Double.isInfinite(d))
        {
            return null;
        }
        return (int) (double) d;
    }


    /**
     * Extracts the {@code component} (0 = year, 1 = month, 2 = day) of the date portion of an
     * ISO-8601 value as a LONG ({@link #isoComponent}). A missing {@code x} yields that missing —
     * its own cell, identity kept (D85c); a present {@code ""}, a malformed prefix, or a component
     * absent at the value's precision yields the computed {@code MIS}, never {@code null}. A
     * component <b>written</b> after an omitted one is not absent ({@code day("2003---15T07:15")}
     * is 15, IV2 (c); {@code PLAN-corej-iso-forms-date-portion} DP-C4).
     */
    private static ComputedVector dateComponent(int rowCount, Vector x, int component)
    {
        return ComputedVector.ofKind(rowCount, DataValueType.LONG, NUMERIC, null, row ->
        {
            TypedValue tv = x.value(row);
            IDataValue cell = tv.cell();
            if (tv.missing() != null)
            {
                return cell;
            }
            if (ScalarSemantics.isMissing(cell))
            {
                return ScalarSemantics.computedMissing();
            }
            Integer v = isoComponent(cell.getValueAsString(), component);
            return v == null ? ScalarSemantics.computedMissing() : (long) (int) v;
        });
    }

    /** Where each component (year, month, day) of a {@code yyyy-MM-dd} prefix ends. */
    private static final int[] COMPONENT_ENDS =
    {
            4, 7, 10
    };

    /** The width of each component (year, month, day) of a {@code yyyy-MM-dd} prefix. */
    private static final int[] COMPONENT_WIDTHS =
    {
            4, 2, 2
    };

    /**
     * The {@code component} (0 = year, 1 = month, 2 = day) of the date portion of {@code value}, or
     * {@code null} when it is absent ({@code PLAN-corej-iso-forms-date-portion} DP-C4).
     *
     * <ol>
     * <li><b>The positional read first</b>, unchanged: the leading {@code YYYY[-MM[-DD]]} prefix,
     * any {@code T…} time part and trailing text ignored, stopping at the first component it cannot
     * read. Whatever it answers stays the answer ({@code year("2024-03-15+05:00")} 2024,
     * {@code year("1950-03-15 10:00")} 1950, {@code year("2003-1")} 2003, {@code day("2003-02-30")}
     * 30 — validity is not re-judged), and an interval's start comes first
     * ({@code year("2003-12-15/PT2H")} 2003).</li>
     * <li><b>Only where it reads nothing:</b> a {@code duration/end} value
     * ({@code PT2H/2003-12-15T10:00}) answers the component of its computed start iff both local
     * bounds of that start ({@link IsoDatePortion#startBounds}) share its prefix — {@code yyyy},
     * {@code yyyy-MM}, {@code yyyy-MM-dd} — (DP-Q1 (b); comparing the component alone is unsound:
     * {@code P1D/2003-12} starts between 30 November and 30 December, both a day 30); any other
     * value whose start half (before a first {@code '/'}) is a masked date reads each component at
     * its own position ({@link ScalarSemantics#isoComponents}, the decoder behind validity, IV2):
     * an omitted component is absent, one written after it is read ({@code day("2003---15T07:15")}
     * 15, {@code month("--12-15T07:15")} 12).</li>
     * </ol>
     */
    private static @Nullable Integer isoComponent(String value, int component)
    {
        Integer positional = positionalComponent(value, component);
        if (positional != null)
        {
            return positional;
        }
        if (!value.isEmpty() && value.charAt(0) == 'P')
        {
            return computedStartComponent(value, component);
        }
        return maskedComponent(value, component);
    }


    /**
     * Parses the {@code component} (0 = year, 1 = month, 2 = day) of the leading
     * {@code YYYY[-MM[-DD]]} prefix of {@code value}, ignoring any {@code T…} time part and any
     * trailing text. Returns {@code null} when the prefix is malformed or the component is absent.
     */
    private static @Nullable Integer positionalComponent(String value, int component)
    {
        String date = value;
        int t = date.indexOf('T');
        if (t >= 0)
        {
            date = date.substring(0, t);
        }
        // YYYY
        if (date.length() < 4 || !isDigits(date, 0, 4))
        {
            return null;
        }
        if (component == 0)
        {
            return Integer.parseInt(date.substring(0, 4));
        }
        // YYYY-MM
        if (date.length() < 7 || date.charAt(4) != '-' || !isDigits(date, 5, 7))
        {
            return null;
        }
        if (component == 1)
        {
            return Integer.parseInt(date.substring(5, 7));
        }
        // YYYY-MM-DD
        if (date.length() < 10 || date.charAt(7) != '-' || !isDigits(date, 8, 10))
        {
            return null;
        }
        return Integer.parseInt(date.substring(8, 10));
    }


    /**
     * DP-Q1 (b): the component of a {@code duration/end} value's computed start, read from its
     * earliest local bound iff the latest shares the component's prefix, else {@code null}.
     */
    private static @Nullable Integer computedStartComponent(String value, int component)
    {
        String @Nullable [] bounds = IsoDatePortion.startBounds(value, false);
        int end = COMPONENT_ENDS[component];
        if (bounds == null || !bounds[0].regionMatches(0, bounds[1], 0, end))
        {
            return null;
        }
        return Integer.parseInt(bounds[0].substring(end - COMPONENT_WIDTHS[component], end));
    }


    /**
     * DP-C4: the component of a masked start half, at its own position — an omitted component is
     * absent, a written one is read; {@code null} for a start half that is not a masked date.
     */
    private static @Nullable Integer maskedComponent(String value, int component)
    {
        int slash = value.indexOf('/');
        String start = slash < 0 ? value : value.substring(0, slash);
        if (!ScalarSemantics.isMaskedDate(start))
        {
            return null;
        }
        IsoDateComponents c = ScalarSemantics.isoComponents(
                ScalarSemantics.stripFractionalSeconds(ScalarSemantics.stripTimezone(start)));
        if (c == null)
        {
            return null;
        }
        int v = switch (component)
        {
        case 0 -> c.year();
        case 1 -> c.month();
        default -> c.day();
        };
        return v == IsoDateComponents.ABSENT ? null : v;
    }


    /** {@code true} iff every character in {@code [from, to)} of {@code s} is an ASCII digit. */
    private static boolean isDigits(String s, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            char ch = s.charAt(i);
            if (ch < '0' || ch > '9')
            {
                return false;
            }
        }
        return true;
    }


    /**
     * {@code upper(x)} / {@code lower(x)}, the <b>scalar kernel</b>: {@link #foldValue} per row —
     * or ONCE when {@code x} is a {@link ConstVector}. A scalar constant ({@code upper("a")})
     * answers a {@code ConstVector} of its folded value, so the result stays dataset-level: a
     * per-row {@code ComputedVector} over a constant has no row 0 on a zero-row table
     * ({@code ComputedVector.value(0)} throws) and is not the constant hand-over form a {@code {}}
     * binding promises (combined review of runbook W2–W8, W4 M2 — the root cause of {@code minus}
     * reading an empty subtrahend over a zero-row dataset). A missing constant is handed through as
     * the very same vector (identity kept, register D36).
     *
     * <p>
     * ⭐ The <b>list form</b> — {@code upper($dataset_variables)} over a broadcast list folded once
     * into one constant, a per-row list ({@code split_by}) folded element by element, a MISSING
     * element carried through unchanged in its position (register D36), and since runbook W1a E4
     * {@code upper(values([X, Y]))} — is no longer this kernel's: it is the descriptor's
     * {@link FunctionDescriptor#liftingElementwise() element-wise lift} ({@code ElementwiseLift}),
     * which hands this kernel one element at a time and regroups. Confirmed as the list form of
     * upper / lower (owner, 2026-09-28, {@code PLAN-case-insensitive-templates} §1 / register CIT
     * §3: "upper allows a list of strings as parameter and returns a list of these strings
     * converted to upper case", "implement lower(...) for the same list as well"): a rule
     * normalises the DATASET side of a name comparison —
     * {@code upper(get_column_order_from_dataset())}, {@code upper(varname())} — against the
     * library's upper-case names (EC-28(a) / Fix #131: the case-insensitive contains twins are
     * spelled {@code contains(upper(ref), upper(lit))}, so a collection must stay a collection for
     * the membership branch in Primitives.substring to see it).
     * </p>
     */
    private static Vector caseFold(int rowCount, Vector x, boolean toLower)
    {
        if (x instanceof ConstVector constant)
        {
            TypedValue tv = constant.value(0);
            return tv.missing() != null ? constant : ConstVector.of(foldValue(tv, toLower));
        }
        if (x.carriesCells())
        {
            // PLAN-engine-operand-carrier-allocation CC-2: every carrier of x is a cell carrier, so
            // the row's cell and the identity decoded from it are the carrier's — no carrier per
            // row
            return new ComputedVector(rowCount, DataValueType.STRING,
                    row -> foldCell(x.cell(row), toLower));
        }
        return new ComputedVector(rowCount, DataValueType.STRING,
                row -> foldValue(x.value(row), toLower));
    }


    /**
     * {@link #foldValue} over a row of a vector that {@linkplain Vector#carriesCells() carries
     * cells}: its cell and the identity decoded from it are the carrier's, so a missing cell is
     * handed through (D36 / D85c) and a present one folded, without a carrier. Returns
     * {@code Object}, as {@link #foldValue} does (review M2: an {@code IDataValue}-returning
     * declaration is a value producer {@code ScalarSemanticsComputedMissingTest} counts).
     */
    private static Object foldCell(IDataValue cell, boolean toLower)
    {
        if (TypedValue.missingIdentityOf(cell) != null)
        {
            return cell;
        }
        String s = cell.getValueAsString();
        return toLower ? s.toLowerCase(Locale.ROOT) : s.toUpperCase(Locale.ROOT);
    }


    /** One value of {@link #caseFold}: a missing kept, a string folded. */
    private static Object foldValue(TypedValue tv, boolean toLower)
    {
        // upper(«missing») is that missing (register D36, identity kept — D85c: the input's
        // own cell is handed through); upper("") = "" (D34 #1, an empty string is present).
        // The boundary is TypedValue.missing(), never Vector.isMissing — the latter is the F3
        // fold and would make upper("") missing.
        if (tv.missing() != null)
        {
            return tv.cell();
        }
        String s = tv.cell().getValueAsString();
        return toLower ? s.toLowerCase(Locale.ROOT) : s.toUpperCase(Locale.ROOT);
    }


    /**
     * Per-row {@code coalesce(a, b[, c])}: the first operand that {@code empty()} would not flag —
     * neither a missing nor {@code ""} ({@link Vector#isMissing}, CO1) — resolved. Once every
     * operand is skipped, the answer is D86a over the operands that are genuinely missing
     * ({@link TypedValue#missing()} non-null; a present {@code ""} contributes no identity): one
     * distinct identity ⇒ that operand's own cell, two or more ⇒ {@code MIS}, none (every operand
     * {@code ""}) ⇒ the computed {@code MIS} ({@code PLAN-missing-identity-nonstring-functions}).
     * So {@code coalesce(.A, "")} is {@code .A}, {@code coalesce(.A, .B)} is {@code MIS}. Never
     * {@code null}: a kept operand is present, so its resolved payload is non-null.
     *
     * <p>
     * ⭐ {@code PLAN-corej-typed-number-carriers} M2 (C86): the kept operand is handed back as
     * {@link #selected} — its own cell when it is cell-sourced (a numeric column's {@code 0} stays
     * a number cell instead of the text {@code "0"}), its payload otherwise.
     * </p>
     */
    private static Object coalesce(Vector a, Vector b, @Nullable Vector c, int row)
    {
        // Each operand's carrier is read once; ScalarSemantics.isMissing over its cell is exactly
        // Vector.isMissing (the CO1 skip predicate), without building the carrier a second time.
        TypedValue ta = a.value(row);
        if (!ScalarSemantics.isMissing(ta.cell()))
        {
            return selected(ta);
        }
        TypedValue tb = b.value(row);
        if (!ScalarSemantics.isMissing(tb.cell()))
        {
            return selected(tb);
        }
        TypedValue tc = c == null ? null : c.value(row);
        if (tc != null && !ScalarSemantics.isMissing(tc.cell()))
        {
            return selected(tc);
        }
        MissingValue missing = ArithmeticSemantics.combinedMissing(ta, tb, tc);
        return missing != null ? ArithmeticSemantics.carrierCell(missing, ta, tb, tc)
                : ScalarSemantics.computedMissing();
    }


    /**
     * The selected operand of a selector, as the row's value (TN-2, M2): a cell-sourced operand
     * whose cell is not text — a numeric column's {@code 0} — hands back its own cell, so the
     * number keeps its type instead of travelling as the text {@code "0"}; everything else is
     * handed back as its {@code present()} payload — a text cell as its text, a literal / computed
     * payload ({@link Number}, {@link Boolean}, a list, a string) as it is.
     *
     * <p>
     * ⚠ Not a bare {@code cell()}: a payload's derived cell renders a number through
     * {@code Double.toString} and would turn a numeric literal into a string payload (census H-1);
     * and a TEXT cell stays its text, because a text payload is what the membership arms parse (D2:
     * {@code coalesce(…, S) in [1]} matches the text {@code "1.0"}, pinned by
     * {@code ExprCompilerResultContentTest}) where a column's own text cell is a hard {@code NaN}
     * ({@code CTC R1}) — phase 1 is verdict-identical (Q-c).
     * </p>
     */
    private static Object selected(TypedValue tv)
    {
        // a present value: present() refuses a missing loudly
        Object payload = tv.present();
        return payload instanceof String && tv.cell().getType() != DataValueType.STRING ? tv.cell()
                : payload;
    }


    /**
     * A selector's declared type: the operands' common type when they all declare the same one,
     * {@code DOUBLE} when they are all numeric but differ ({@code LONG} and {@code DOUBLE}), else
     * {@code STRING} — the type a selector was declared before TN-2.
     */
    private static DataValueType selectedType(Vector a, Vector b, @Nullable Vector c)
    {
        DataValueType ta = a.declaredType();
        DataValueType tb = b.declaredType();
        DataValueType tc = c == null ? ta : c.declaredType();
        if (ta == tb && tb == tc)
        {
            return ta;
        }
        return agreedKind(a, b, c) == ColumnTypeGate.Kind.NUMERIC ? DataValueType.DOUBLE
                : DataValueType.STRING;
    }


    /**
     * The kind every operand of a selector agrees on ({@link Vector#definiteKind()}, TN-2): each
     * operand's kind ({@link ColumnTypeGate#operandKind} — terminal review H1: a vector declared
     * {@code STRING} because its type is unknown, a per-row {@code colref}, contributes none); any
     * operand without one (a {@code MISSING} / boolean / date declaration, an unknown type) or a
     * disagreement ⇒ {@code null}.
     */
    private static ColumnTypeGate.@Nullable Kind agreedKind(Vector a, Vector b, @Nullable Vector c)
    {
        var ka = ColumnTypeGate.operandKind(a);
        var kb = ColumnTypeGate.operandKind(b);
        var kc = c == null ? ka : ColumnTypeGate.operandKind(c);
        return ka != null && ka == kb && kb == kc ? ka : null;
    }


    /**
     * Whether every operand of a selector is blank ({@code ECT-Q5} ⓐ): then every row of the
     * selector is blank too. Asked only by the column-type gate at its throw point.
     */
    private static boolean allBlank(Vector a, Vector b, @Nullable Vector c)
    {
        return ColumnTypeGate.isBlankVector(a) && ColumnTypeGate.isBlankVector(b)
                && (c == null || ColumnTypeGate.isBlankVector(c));
    }


    /**
     * Extracts a broadcast constant string from a (literal) operand vector — the literal text used
     * by {@code contains}/{@code starts_with}/{@code ends_with} and the affix-regex patterns
     * (mirroring the legacy {@code resolveLiteral} path). The compiler binds these operands as
     * broadcast {@code ConstVector}s, so any row index reads the same value.
     */
    private static String constString(Vector v)
    {
        TypedValue only = v.value(0);
        return only.missing() != null ? "" : only.present().toString();
    }


    private static void value(List<FunctionDescriptor> fns, String name, EvalFunction fn)
    {
        fns.add(new FunctionDescriptor(name, List.of(p("x")), FunctionKind.VALUE, fn));
    }


    /** As {@link #value(List, String, EvalFunction)} with the declared parameters. */
    private static void value(List<FunctionDescriptor> fns, String name, List<Parameter> params,
            EvalFunction fn)
    {
        fns.add(new FunctionDescriptor(name, params, FunctionKind.VALUE, fn));
    }

    /** The {@code unit=} parameter of {@code len} / {@code max_value_length} (runbook W1b BL1). */
    public static final String UNIT_PARAMETER = "unit";

    /** The {@code encoding=} parameter of {@code len} / {@code max_value_length} (BL1). */
    public static final String ENCODING_PARAMETER = "encoding";

    /** {@code unit="bytes"}: the value encoded in the charset. */
    public static final String UNIT_BYTES = "bytes";

    /** {@code unit="chars"} (the default): characters. */
    public static final String UNIT_CHARS = "chars";

    /** The closed vocabulary of {@code unit=}. */
    public static final Set<String> UNITS = Set.of(UNIT_BYTES, UNIT_CHARS);

    /** Whether a {@code unit=} operand says {@code "bytes"} (absent / {@code "chars"}: no). */
    public static boolean countsBytes(@Nullable Vector unit)
    {
        return unit != null && UNIT_BYTES.equals(scalarText(unit));
    }


    /**
     * The charset a byte count encodes with (runbook W1b BL1): the one the encoding operand names,
     * or {@code null} when that operand is missing, blank or {@code MIXED} — the table declared no
     * single decode charset, so the byte count is unknown and the answer is missing. A written
     * literal was validated at load ({@code ExprCompiler.rejectNonLiteralStaticStrings}); a table's
     * own charset name the JVM does not know answers missing too.
     */
    public static @Nullable Charset charsetOf(@Nullable Vector encoding)
    {
        String name = encoding == null ? null : scalarText(encoding);
        if (name == null || name.isBlank() || "MIXED".equalsIgnoreCase(name.trim()))
        {
            return null;
        }
        try
        {
            return Charset.forName(name.trim());
        }
        catch (IllegalArgumentException unknown)
        {
            return null;
        }
    }


    /** The text of a scalar operand's first cell, or {@code null} when missing. */
    private static @Nullable String scalarText(Vector v)
    {
        TypedValue tv = v.value(0);
        if (tv.missing() != null)
        {
            return null;
        }
        return tv.present().toString();
    }


    /**
     * As {@link #value(List, String, EvalFunction)}, the one-parameter transform declared
     * {@linkplain FunctionDescriptor#liftingElementwise() element-wise}: {@code fn} is the scalar
     * kernel, the registered function its lift over a list at {@code x}.
     */
    private static void elementwise(List<FunctionDescriptor> fns, String name, EvalFunction fn)
    {
        elementwise(fns, name, List.of(p("x")), fn);
    }


    /**
     * As {@link #elementwise(List, String, EvalFunction)} with the declared parameters: the value
     * parameter 0 lifts, every other parameter stays scalar per row (owner Q3).
     */
    private static void elementwise(List<FunctionDescriptor> fns, String name,
            List<Parameter> params, EvalFunction fn)
    {
        fns.add(new FunctionDescriptor(name, params, FunctionKind.VALUE, fn).liftingElementwise());
    }


    /**
     * Whether the {@code case_sensitive=} flag at {@code slot} asks for a case-insensitive compare
     * (CI-Q6 (a)): {@link net.cumba.corej.core.expr.eval.CaseFold#caseSensitive}'s reading — an
     * absent slot is the case-sensitive default.
     */
    private static boolean caseInsensitive(List<Vector> args, int slot, int rowCount)
    {
        return !net.cumba.corej.core.expr.eval.CaseFold
                .caseSensitive(slot < args.size() ? args.get(slot) : null, rowCount);
    }


    private static void bool(List<FunctionDescriptor> fns, String name, List<Parameter> params,
            EvalFunction fn)
    {
        fns.add(new FunctionDescriptor(name, params, FunctionKind.BOOLEAN, fn));
    }

    /** The per-call flag {@code negative=} of {@code is_valid_duration}. */
    public static final String NEGATIVE_PARAMETER = "negative";

    /** The absent-flag default of {@code negative=}: the unsigned ISO 8601 grammar only. */
    public static final boolean NEGATIVE_DEFAULT = false;

    /**
     * {@code is_valid_duration}'s {@code negative=} flag, read once per call (review RB6 L5) the
     * way {@code CaseFold.caseSensitive} reads {@code case_sensitive=}: through
     * {@code Minus.operandValue}, so a zero-row table reads it as absent, never as row 0; absent or
     * a missing value is the default {@code false}; a computed value of another type — reachable
     * only where stage A does not type the call — is the rule's ERROR (D35 "written wrong"), never
     * a silent {@code false}.
     *
     * @param flag
     *            the flag's vector, or {@code null} when the parameter is absent
     * @param rowCount
     *            the run's row count
     * @return whether the signed grammar is admitted
     */
    static boolean negativeFlag(@Nullable Vector flag, int rowCount)
    {
        TypedValue carried = net.cumba.corej.core.exec.Minus.operandValue(flag, rowCount);
        if (carried == null || carried.missing() != null)
        {
            // absent, a zero-row table or a missing value: the default
            return NEGATIVE_DEFAULT;
        }
        Object value = carried.present();
        if (value instanceof Boolean flagValue)
        {
            return flagValue;
        }
        throw new net.cumba.corej.core.expr.RuleDefinitionException(
                "argument 'negative' takes a boolean (true or false), not the value " + value);
    }


    /**
     * As {@link #bool}, the predicate declared {@linkplain FunctionDescriptor#liftingElementwise()
     * element-wise} ({@code PLAN-elementwise-boolean-predicates} Q1 / Q5, runbook W1a EB1): the 16
     * one-subject well-formedness predicates the owner ruled into the initial roster. {@code fn} is
     * the scalar kernel (a {@code BitSet} over its run); over a list at parameter 0 the registered
     * function answers a {@code BoolListVector} the quantifiers {@code any} / {@code all} /
     * {@code none} fold. The two-operand predicates stay scalar: the list-elementwise gap plan
     * lifts none of their parameters (its Q1 (b)) — "x contains any element of a list" is the
     * dedicated {@code contains_any(x, list)}, registered with the substring block.
     */
    private static void predicate(List<FunctionDescriptor> fns, String name, List<Parameter> params,
            EvalFunction fn)
    {
        fns.add(new FunctionDescriptor(name, params, FunctionKind.BOOLEAN, fn)
                .liftingElementwise());
    }


    /**
     * The 21 dataset-level list functions of wave 4 ({@code PLAN-list-functions} §2.2): the LIBRARY
     * walks ({@link net.cumba.corej.core.exec.LibraryLists}), the per-row parent walk
     * ({@link net.cumba.corej.core.exec.ParentModelColumnOrder}), the DEFINE walks
     * ({@link net.cumba.corej.core.exec.DefineLists}), the inventory / schema walks
     * ({@link net.cumba.corej.core.exec.InventoryLists}) and
     * {@link net.cumba.corej.core.exec.Minus}.
     */
    private static void registerListFunctions(List<FunctionDescriptor> fns)
    {
        net.cumba.corej.core.expr.eval.ProviderNeed library = net.cumba.corej.core.expr.eval.ProviderNeed.LIBRARY;
        net.cumba.corej.core.expr.eval.ProviderNeed define = net.cumba.corej.core.expr.eval.ProviderNeed.DEFINE;
        // the zero-argument LIBRARY walks
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.REQUIRED_VARIABLES, List.of(),
                net.cumba.corej.core.exec.LibraryLists::requiredVariables, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.EXPECTED_VARIABLES, List.of(),
                net.cumba.corej.core.exec.LibraryLists::expectedVariables, library);
        // PLAN-corej-engine-cdash-metadata CE-Q1: core=[…] keeps the IG's fields of those core
        // values — a list literal of the closed vocabulary (ExprCompiler.STATIC_LIST_VOCABULARIES;
        // the package standard's own vocabulary is the loader's check)
        // PLAN-corej-engine-pack-l-gaps G-517 (EP-D4 (1)): library_domain= names another
        // domain's field list — a per-call string (ListOperandLevel.PER_CALL_PARAMETERS)
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY,
                List.of(opt(net.cumba.corej.core.exec.LibraryLists.CORE_PARAMETER,
                        new ListOf(Primitive.STRING)),
                        opt(net.cumba.corej.core.exec.LibraryLists.LIBRARY_DOMAIN_PARAMETER,
                                Primitive.STRING)),
                net.cumba.corej.core.exec.LibraryLists::columnOrderFromLibrary, library);
        // PLAN-corej-engine-pack-l-gaps EG-FSC-02 (EP-D4 (2)): per row, the bound IG's variables
        // of the dataset the row's value names (the Library twin of referenced_dataset_variables,
        // W7 D-W7-6); core= as on get_column_order_from_library (a literal list of the closed
        // vocabulary). NOT aggregating: one list per row.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ReferencedLibraryVariables.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE),
                        opt(net.cumba.corej.core.exec.ReferencedLibraryVariables.CORE_PARAMETER,
                                new ListOf(Primitive.STRING))),
                FunctionKind.VALUE, net.cumba.corej.core.exec.ReferencedLibraryVariables::evaluate)
                        .withProvider(library));
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.GET_MODEL_COLUMN_ORDER, List.of(),
                net.cumba.corej.core.exec.LibraryLists::modelColumnOrder, library);
        // PLAN-corej-engine-pack-l-gaps G-513 (EP-D1 / EP-D2): the CDASH Model reads of a CDASHIG
        // run — a class's roots (class= a literal of CdashModelReads.CLASSES) and the timing set
        // with the dataset's prefix; every other run SKIPs them
        listFn(fns, net.cumba.corej.core.exec.CdashModelReads.ROOTS,
                List.of(p(net.cumba.corej.core.exec.CdashModelReads.CLASS_PARAMETER,
                        Primitive.STRING)),
                net.cumba.corej.core.exec.CdashModelReads::roots, library);
        listFn(fns, net.cumba.corej.core.exec.CdashModelReads.TIMING_FIELDS, List.of(),
                net.cumba.corej.core.exec.CdashModelReads::timingFields, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.GET_PERMITTED_COLUMN_ORDER, List.of(),
                net.cumba.corej.core.exec.LibraryLists::permittedColumnOrder, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.VARIABLE_NAMES, List.of(),
                net.cumba.corej.core.exec.LibraryLists::variableNames, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.STANDARD_DOMAINS, List.of(),
                net.cumba.corej.core.exec.LibraryLists::standardDomains, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.NATURAL_KEY_VARIABLES, List.of(),
                net.cumba.corej.core.exec.LibraryLists::naturalKeyVariables, library);
        // the LIBRARY walks with keyword parameters read once per call: the closed vocabularies
        // (key_name, model_class, level, returntype) are literals checked by the compile seam
        // ExprCompiler.rejectNonLiteralListArguments (D-W4-3); key_value, codelists and
        // ct_package_types take any dataset-level expression since W1a BS1, judged by their level
        // (ListOperandLevel.PER_CALL_PARAMETERS)
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.GET_DATASET_FILTERED_VARIABLES, List.of(
                opt(net.cumba.corej.core.exec.LibraryLists.KEY_NAME_PARAMETER, Primitive.STRING),
                opt(net.cumba.corej.core.exec.LibraryLists.KEY_VALUE_PARAMETER, Primitive.STRING)),
                net.cumba.corej.core.exec.LibraryLists::datasetFilteredVariables, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.GET_MODEL_FILTERED_VARIABLES, List.of(
                opt(net.cumba.corej.core.exec.LibraryLists.KEY_NAME_PARAMETER, Primitive.STRING),
                opt(net.cumba.corej.core.exec.LibraryLists.KEY_VALUE_PARAMETER, Primitive.STRING),
                opt(net.cumba.corej.core.exec.LibraryLists.MODEL_CLASS_PARAMETER,
                        Primitive.STRING)),
                net.cumba.corej.core.exec.LibraryLists::modelFilteredVariables, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.VALID_CODELIST_DATES,
                List.of(opt(net.cumba.corej.core.exec.LibraryLists.CT_PACKAGE_TYPES_PARAMETER,
                        new ListOf(Primitive.STRING))),
                net.cumba.corej.core.exec.LibraryLists::validCodelistDates, library);
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.CODELIST_TERMS,
                List.of(p(net.cumba.corej.core.exec.LibraryLists.CODELISTS_PARAMETER,
                        new ListOf(Primitive.STRING)),
                        p(net.cumba.corej.core.exec.LibraryLists.LEVEL_PARAMETER, Primitive.STRING),
                        opt(net.cumba.corej.core.exec.LibraryLists.RETURNTYPE_PARAMETER,
                                Primitive.STRING)),
                net.cumba.corej.core.exec.LibraryLists::codelistTerms, library);
        // PLAN-feature-store-iso3166-countries ISO-D7: the list= literal of a closed vocabulary
        // (ExprCompiler.STATIC_STRING_VOCABULARIES)
        listFn(fns, net.cumba.corej.core.exec.LibraryLists.REFERENCE_TERMS,
                List.of(p(net.cumba.corej.core.exec.LibraryLists.LIST_PARAMETER, Primitive.STRING)),
                net.cumba.corej.core.exec.LibraryLists::referenceTerms, library);
        // PLAN-ct-class-exemption-data-rules CC1: both parameters required, each a closed
        // vocabulary held to a literal (ExprCompiler.STATIC_STRING_VOCABULARIES).
        // PLAN-corej-engine-sdtm-increment-gaps G-351 (ENG-D11): the optional instrument= is the
        // record's --CAT column; the one descriptor is an aggregate only while it is unbound — a
        // bound column keeps its ROW demand, so each row answers its own instrument's terms.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.LibraryLists.CT_CLASS_TERMS, List
                .of(p(net.cumba.corej.core.exec.LibraryLists.CT_CLASS_PARAMETER, Primitive.STRING),
                        p(net.cumba.corej.core.exec.LibraryLists.CT_ROLE_PARAMETER,
                                Primitive.STRING),
                        opt(net.cumba.corej.core.exec.LibraryLists.INSTRUMENT_PARAMETER,
                                Primitive.COLUMN_REFERENCE)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.LibraryLists::ctClassTerms)
                        .aggregating()
                        .perRowWhenBound(
                                net.cumba.corej.core.exec.LibraryLists.INSTRUMENT_PARAMETER)
                        .withProvider(library));
        // get_parent_model_column_order(RDOMAIN) — the one PER-ROW list: the parent column is an
        // explicit COLUMN reference (D-W4-2), whose ROW demand is what makes the binding per-row;
        // not an aggregate.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ParentModelColumnOrder.NAME,
                List.of(p("name", Primitive.COLUMN_REFERENCE)), FunctionKind.VALUE,
                net.cumba.corej.core.exec.ParentModelColumnOrder::evaluate).withProvider(library));
        // model_qualifier_label(FATESTCD) — PLAN-corej-engine-sdtm-increment-gaps G-400: a per-row
        // STRING value (the name is an ordinary value operand, so its ROW demand makes the call
        // per-row); a MissingValue for a non-qualifier, SKIPPED when no model is served.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ModelQualifierLabel.NAME,
                List.of(p(net.cumba.corej.core.exec.ModelQualifierLabel.NAME_PARAMETER,
                        Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.ModelQualifierLabel::evaluate)
                        .withProvider(library));
        // model_qualifier_name(FATEST) — PLAN-engine-model-qualifier-fragment G-414: the reverse,
        // per row as its forward; a MissingValue where no qualifier, or two, carry the label.
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ModelQualifierName.NAME,
                List.of(p(net.cumba.corej.core.exec.ModelQualifierName.LABEL_PARAMETER,
                        Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.ModelQualifierName::evaluate)
                        .withProvider(library));
        // PLAN-corej-engine-pack-l-gaps U4 (EP-Q2 (a)): pk_normalization(PPTESTCD) — a per-row
        // STRING (the code is an ordinary value operand, so its ROW demand makes the call per-row),
        // the class from the bound PKPARM test name; a MissingValue for a code the CT does not
        // hold, SKIPPED for a term in no class or two, or no PK parameter terminology. Its
        // pk_unit_terms(normalization=) is a dataset-level list (a literal of UNIT_CLASSES).
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.PkNormalization.NAME,
                List.of(p(net.cumba.corej.core.exec.PkNormalization.CODE_PARAMETER,
                        Primitive.STRING)),
                FunctionKind.VALUE, net.cumba.corej.core.exec.PkNormalization::evaluate)
                        .withProvider(library));
        listFn(fns, net.cumba.corej.core.exec.PkNormalization.UNIT_TERMS,
                List.of(p(net.cumba.corej.core.exec.PkNormalization.NORMALIZATION_PARAMETER,
                        Primitive.STRING)),
                net.cumba.corej.core.exec.PkNormalization::unitTerms, library);
        // PLAN-corej-engine-pack-l-gaps P10b (G-511, EP-Q1 (a)): collected_date_convention(part)
        // — the study's declared month names or layouts, a dataset-level list read from the run's
        // own convention (no provider); an undeclared part SKIPs the rule naming it
        listFn(fns, net.cumba.corej.core.exec.CollectedDateConvention.NAME,
                List.of(p(net.cumba.corej.core.exec.CollectedDateConvention.PART_PARAMETER,
                        Primitive.STRING)),
                net.cumba.corej.core.exec.CollectedDateConvention::evaluate, null);
        // the DEFINE walks
        listFn(fns, net.cumba.corej.core.exec.DefineLists.DEFINE_VARIABLE_NAMES, List.of(),
                net.cumba.corej.core.exec.DefineLists::defineVariableNames, define);
        listFn(fns, net.cumba.corej.core.exec.DefineLists.DEFINE_DATASET_NAMES, List.of(),
                net.cumba.corej.core.exec.DefineLists::defineDatasetNames, define);
        listFn(fns, net.cumba.corej.core.exec.DefineLists.DEFINE_KEY_VARIABLES, List.of(),
                net.cumba.corej.core.exec.DefineLists::defineKeyVariables, define);
        // PLAN-engine-gap-define-has-no-data (EG-2): the def:HasNoData="Yes" definitions
        listFn(fns, net.cumba.corej.core.exec.DefineLists.DEFINE_NO_DATA_DATASET_NAMES, List.of(),
                net.cumba.corej.core.exec.DefineLists::defineNoDataDatasetNames, define);
        // the inventory / schema walks (no provider)
        listFn(fns, net.cumba.corej.core.exec.InventoryLists.GET_COLUMN_ORDER_FROM_DATASET,
                List.of(), net.cumba.corej.core.exec.InventoryLists::columnOrderFromDataset, null);
        listFn(fns, net.cumba.corej.core.exec.InventoryLists.DATASET_NAMES, List.of(),
                net.cumba.corej.core.exec.InventoryLists::datasetNames, null);
        listFn(fns, net.cumba.corej.core.exec.InventoryLists.STUDY_DOMAINS, List.of(),
                net.cumba.corej.core.exec.InventoryLists::studyDomains, null);
        listFn(fns, net.cumba.corej.core.exec.InventoryLists.SPLIT_SIBLING_LENGTH_MISMATCH,
                List.of(), net.cumba.corej.core.exec.InventoryLists::splitSiblingLengthMismatch,
                null);
        listFn(fns, net.cumba.corej.core.exec.InventoryLists.DUPLICATE_LABEL_VARIABLES, List.of(),
                net.cumba.corej.core.exec.InventoryLists::duplicateLabelVariables, null);
        // minus(value, subtract=) — two list operands ($-bindings or static list literals);
        // subtract is REQUIRED (D-W4-4). Typed list<unknown> since PLAN-minus-lists-only (runbook
        // W4 M1, owner #3 "lists only", union's contract): stage A refuses a scalar-typed operand
        // (PARAMETER_TYPE), the run time a single value (Minus.listOnly). They were untyped while
        // ElementTable typed upper($list) STRING — retired by stage-A arming G2 (a list now).
        listFn(fns, net.cumba.corej.core.exec.Minus.NAME, List.of(
                p(net.cumba.corej.core.exec.Minus.VALUE_PARAMETER, new ListOf(Unknown.UNKNOWN)),
                p(net.cumba.corej.core.exec.Minus.SUBTRACT_PARAMETER, new ListOf(Unknown.UNKNOWN))),
                net.cumba.corej.core.exec.Minus::evaluate, null);
        // union(a, b, more...) — PLAN-union-function (runbook W1a U1): two or more dataset-level
        // list operands, typed list<unknown> so stage A refuses a scalar-typed operand
        // (PARAMETER_TYPE) and joins the element types; the collector takes the 3rd operand on.
        listFn(fns, net.cumba.corej.core.exec.Union.NAME, List.of(
                p(net.cumba.corej.core.exec.Union.FIRST_PARAMETER, new ListOf(Unknown.UNKNOWN)),
                p(net.cumba.corej.core.exec.Union.SECOND_PARAMETER, new ListOf(Unknown.UNKNOWN)),
                Parameter.collector(net.cumba.corej.core.exec.Union.MORE_PARAMETER,
                        new ListOf(new ListOf(Unknown.UNKNOWN)))),
                net.cumba.corej.core.exec.Union::evaluate, null);
    }


    /**
     * The six dataset-level scalar / metadata functions of wave 4b
     * ({@code PLAN-scalar-metadata-functions} §2.2, {@link ScalarMetadataFunctions}). Registered
     * through {@link #listFn} for its shape (VALUE, aggregate, optional capability) — none of them
     * answers a list.
     */
    private static void registerScalarFunctions(List<FunctionDescriptor> fns)
    {
        net.cumba.corej.core.expr.eval.ProviderNeed library = net.cumba.corej.core.expr.eval.ProviderNeed.LIBRARY;
        listFn(fns, ScalarMetadataFunctions.DOMAIN_IS_CUSTOM, List.of(),
                ScalarMetadataFunctions::domainIsCustom, library);
        listFn(fns, ScalarMetadataFunctions.DATASET_CLASS_FROM_LIBRARY, List.of(),
                ScalarMetadataFunctions::datasetClassFromLibrary, library);
        // PLAN-engine-gap-define-version-accessor (EG-3, EGV-D4): the bound define's
        // def:DefineVersion, a run-level STRING; no Define SKIPs (the DEFINE need)
        listFn(fns, ScalarMetadataFunctions.DEFINE_VERSION, List.of(),
                ScalarMetadataFunctions::defineVersion,
                net.cumba.corej.core.expr.eval.ProviderNeed.DEFINE);
        // extract_metadata("file_format") — the metadata KEY, any dataset-level string since W1a
        // BS1 (R6: KEEP-name).
        listFn(fns, ScalarMetadataFunctions.EXTRACT_METADATA,
                List.of(p(ScalarMetadataFunctions.NAME_PARAMETER, Primitive.STRING)),
                ScalarMetadataFunctions::extractMetadata, null);
        // cross_dataset_variable_metadata("label", domain="ADSL" | "*") — the attribute KEY and the
        // source dataset (or the `*` pattern), both string literals: a DATASET_REFERENCE (D10)
        // cannot hold `*`. The answer is the per-variable map (D-W4b-1). ⭐ domain is a NAME SLOT
        // (PLAN-string-literal-prefix-rewrite phase 0: a dataset name, measured by behaviour);
        // the attribute key is a value.
        fns.add(new FunctionDescriptor(ScalarMetadataFunctions.CROSS_DATASET_VARIABLE_METADATA,
                List.of(p(ScalarMetadataFunctions.NAME_PARAMETER, Primitive.STRING),
                        p(ScalarMetadataFunctions.DOMAIN_PARAMETER, Primitive.STRING).asNameSlot()),
                FunctionKind.VALUE, ScalarMetadataFunctions::crossDatasetVariableMetadata)
                        .answeringPerVariable());
        // variable_count("--LNKGRP") | variable_count(name_pattern="^.+FL$") | variable_count():
        // the template and the pattern are mutually exclusive (a load error, D-W4b-4).
        listFn(fns, ScalarMetadataFunctions.VARIABLE_COUNT,
                List.of(opt(ScalarMetadataFunctions.NAME_PARAMETER, Primitive.STRING),
                        opt(ScalarMetadataFunctions.PATTERN_PARAMETER, Primitive.STRING)),
                ScalarMetadataFunctions::variableCount, null);
        // column_series_metadata("COVAL", name_pattern="^COVAL\\d+$", min_length=200) — ⭐ name,
        // the un-numbered base column, is a NAME SLOT (PLAN-string-literal-prefix-rewrite phase
        // 0); variable_count's name is not marked — D92a keeps its fold template.
        listFn(fns, ScalarMetadataFunctions.COLUMN_SERIES_METADATA,
                List.of(opt(ScalarMetadataFunctions.NAME_PARAMETER, Primitive.STRING).asNameSlot(),
                        p(ScalarMetadataFunctions.PATTERN_PARAMETER, Primitive.STRING),
                        opt(ScalarMetadataFunctions.MIN_LENGTH_PARAMETER, Primitive.NUMBER)),
                ScalarMetadataFunctions::columnSeriesMetadata, null);
    }


    /** A dataset-level list function: VALUE kind, an aggregate, with an optional capability. */
    private static void listFn(List<FunctionDescriptor> fns, String name, List<Parameter> params,
            EvalFunction fn, net.cumba.corej.core.expr.eval.@Nullable ProviderNeed need)
    {
        FunctionDescriptor d = new FunctionDescriptor(name, params, FunctionKind.VALUE, fn)
                .aggregating();
        fns.add(need == null ? d : d.withProvider(need));
    }


    /** A required parameter of unspecified type (stage B / the element table decide). */
    private static Parameter p(String name)
    {
        return Parameter.required(name, Unknown.UNKNOWN);
    }


    /** A required parameter of the given declared type. */
    private static Parameter p(String name, ExprType type)
    {
        return Parameter.required(name, type);
    }


    /** An optional parameter of the given declared type. */
    private static Parameter opt(String name, ExprType type)
    {
        return Parameter.optional(name, type);
    }


    /**
     * A broadcast BOOLEAN result: every row set when {@code on}, else none (§9.C gate builtins).
     */
    private static BitSet allRows(int rowCount, boolean on)
    {
        BitSet b = new BitSet(rowCount);
        if (on)
        {
            b.set(0, rowCount);
        }
        return b;
    }


    /**
     * Whether a broadcast binding {@code result} is usable — not {@code null} and not an empty list
     * (an unresolved lookup, or a capability-carrying function's unusable answer caught into the
     * empty result). The {@code available(<x>)} gate folds this to a Precondition verdict. (Moved
     * from the retired operation executor in runbook W8.)
     */
    private static boolean resultAvailable(TypedValue result)
    {
        return result.missing() == null
                && !(result.present() instanceof Collection<?> c && c.isEmpty());
    }

}
