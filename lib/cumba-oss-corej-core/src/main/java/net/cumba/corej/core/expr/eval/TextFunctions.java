package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.IllegalFormatException;
import java.util.List;
import java.util.Locale;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * The text conversions of {@code PLAN-dynamic-column-functions} §2.1 / §2.2 — {@code str(x)},
 * {@code printf(format, args…)} and {@code lpad(x, width, fill)} — as ordinary registered
 * functions, each with one evaluation.
 *
 * <p>
 * ⭐ <b>{@code str}'s rendering is the one the engine already compares with</b> — a cell's own TEXT
 * ({@link IDataValue#getValueAsString()}: a DOUBLE cell's cleaned plain text, NCL D2 /
 * {@code DataValueSupport.toCleanText}; a LONG's exact digits; a character value verbatim) and a
 * computed number's plain notation ({@link ExprCompiler#canonicalNumberText}: no {@code .0} on an
 * integral value, never scientific, a LONG above 2^53 exact). That is exactly what the retired
 * {@code str(A) == str(B)} comparison marker compared ({@code Primitives.equality}'s
 * type-insensitive fold, {@code targetString}), so {@code str(A) == str(B)} as an ordinary string
 * equality answers as the marker did (owner Q8, Q10). A missing value in gives that missing value
 * out (D36, D85c).
 * </p>
 *
 * <p>
 * ⭐ <b>{@code printf} brings no locale and no second format language</b> (§2.2): it runs under
 * {@link Locale#ROOT} always, accepts only {@code %s %d %f %e %x %%} with the flags
 * {@code 0 - + space}, width and precision, and its format is a string literal checked at load
 * ({@link #validateCall}). {@code %d} / {@code %x} take an <b>integral</b> number — a non-integral
 * value or a present non-number yields a computed missing, never the {@code (long) d} truncation
 * {@code ${VAR:%02d}} keeps (Q1 applies when the respelling plan moves those tokens); {@code %x}
 * takes a non-negative one (a negative value is a computed missing, never a two's complement). ⭐
 * Integrality is judged on the <b>raw</b> value with the engine's own tolerance
 * ({@link ScalarSemantics#numericEquals}{@code (d, rint(d))}, the D84 precedent: a comparison reads
 * the raw value, never the cleaned one), so SAS noise on an integral period does not read as
 * non-integral, and {@code %f} / {@code %e} format the raw double (review round 1, lane C F4).
 * </p>
 *
 * <p>
 * ⭐ <b>{@code put(x, format)} and {@code putn(x, format)}</b> ({@code PLAN-feature-engine-language}
 * EL3; owner 2026-10-31: the names after SAS — {@code put} formats any value, {@code putn} numeric
 * variables only — with printf's vocabulary "for now", under {@link Locale#ROOT}) are a
 * one-conversion wrapper over {@code printf}: the format is a string literal holding exactly one
 * conversion and no other text (EL3-P1; {@code "%05.1f"}, {@code "%3d"}, {@code "%-8s"}), checked
 * at load ({@link #validatePutCall}); {@code putn} takes a numeric conversion only and refuses a
 * string literal value. Per row they are {@code printf(format, x)}: a missing {@code x} is that
 * missing (identity kept), a value the conversion cannot take is the computed {@code MIS} — a text
 * cell at a numeric conversion included, {@code "3"} too (write {@code putn(num(X), …)}).
 * </p>
 */
public final class TextFunctions
{

    /** The function names. */
    public static final String STR = "str";

    /** {@code printf}. */
    public static final String PRINTF = "printf";

    /** {@code lpad}. */
    public static final String LPAD = "lpad";

    /** {@code put} — one conversion, any value ({@code PLAN-feature-engine-language} EL3). */
    public static final String PUT = "put";

    /** {@code putn} — one numeric conversion, numeric values only (EL3). */
    public static final String PUTN = "putn";

    /** The numeric conversions, as {@code putn}'s refusal names them. */
    private static final String NUMERIC_CONVERSIONS = String.join(" ", "%d", "%f", "%e", "%x");

    private TextFunctions()
    {
    }

    // ------------------------------------------------------------------
    // str
    // ------------------------------------------------------------------


    /**
     * {@code str(x)} over a vector.
     *
     * @param rowCount
     *            the run's row count
     * @param x
     *            the operand
     * @return the per-row text; a missing row is that missing
     */
    public static Vector str(int rowCount, Vector x)
    {
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tv = x.value(row);
            if (tv.missing() != null)
            {
                return tv.cell();
            }
            String text = text(tv);
            return text != null ? text : ScalarSemantics.computedMissing();
        });
    }


    /**
     * The text of a present value — the rendering {@code str} publishes, or {@code null} when the
     * value has no scalar text (a list).
     *
     * @param tv
     *            a present value
     * @return its text, or {@code null}
     */
    static @Nullable String text(TypedValue tv)
    {
        // present() answers a cell-sourced value's cell text and a payload carrier's payload, and
        // refuses a missing carrier (every caller answers that case first; T2 fold M2 of
        // PLAN-retire-untyped-resolved-view: a cell branch of its own read a missing cell's marker
        // text silently)
        Object payload = tv.present();
        if (payload instanceof Number n)
        {
            return ExprCompiler.canonicalNumberText(n);
        }
        if (payload instanceof java.util.Collection<?>)
        {
            return null;
        }
        return String.valueOf(payload);
    }

    // ------------------------------------------------------------------
    // lpad
    // ------------------------------------------------------------------


    /**
     * {@code lpad(x, width, fill)}: {@code x} left-padded with {@code fill} to {@code width}
     * characters; a longer {@code x} is returned unchanged, never truncated; a missing {@code x} is
     * that missing. {@code width} and {@code fill} are read per row; a missing, negative or
     * non-integral {@code width}, a {@code width} above {@link #MAX_WIDTH} (a data-derived huge
     * width must not allocate), or a {@code fill} that is not exactly one character, answers the
     * computed missing (a data problem, never an error — D35). The same defects in a LITERAL
     * argument are load errors ({@link #validateLpadCall}).
     *
     * @param rowCount
     *            the run's row count
     * @param x
     *            the text
     * @param width
     *            the target width
     * @param fill
     *            the one-character fill, or {@code null} for the default {@code " "}
     * @return the padded text
     */
    public static Vector lpad(int rowCount, Vector x, Vector width, @Nullable Vector fill)
    {
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tx = x.value(row);
            if (tx.missing() != null)
            {
                return tx.cell();
            }
            String s = text(tx);
            Long w = integral(width.value(row));
            String f = fill == null ? " " : oneChar(fill.value(row));
            if (s == null || w == null || w < 0 || w > MAX_WIDTH || f == null)
            {
                return ScalarSemantics.computedMissing();
            }
            int pad = w.intValue() - s.codePointCount(0, s.length());
            return pad <= 0 ? s : f.repeat(pad) + s;
        });
    }

    /**
     * The widest {@code lpad} result: a width above it answers the computed missing (per row) or is
     * a load error (a literal) — review round 1, lane A L2: a data-derived width of 10^9 would
     * otherwise allocate a gigabyte per row.
     */
    public static final int MAX_WIDTH = 32767;

    /**
     * The load-time check of an {@code lpad} call's LITERAL arguments (review round 1, lane C F7;
     * D35 "written wrong"): a literal {@code width} must be an integral number in
     * {@code [0, MAX_WIDTH]}, and a literal {@code fill} exactly one character. A column or
     * computed argument is judged per row instead (a computed missing).
     *
     * @param bound
     *            the bound arguments {@code x, width[, fill]}
     * @throws IllegalArgumentException
     *             naming the defect
     */
    static void validateLpadCall(List<? extends @Nullable Expr> bound)
    {
        if (bound.size() > 1 && bound.get(1) instanceof Expr.Lit width)
        {
            boolean integralInRange = width.kind() == Expr.LitKind.NUMBER
                    && width.value() instanceof Number n
                    && Double.compare(n.doubleValue(), Math.rint(n.doubleValue())) == 0
                    && n.doubleValue() >= 0 && n.doubleValue() <= MAX_WIDTH;
            if (!integralInRange)
            {
                throw new IllegalArgumentException("argument 'width' of 'lpad' takes an integral"
                        + " number from 0 to " + MAX_WIDTH + ", not " + width.value());
            }
        }
        // Review round 2 (L4): EVERY written fill is judged by the text it pads with — a number
        // literal (`lpad(X, 3, 0)`) by its plain text, exactly as the per-row read renders it.
        if (bound.size() > 2 && bound.get(2) instanceof Expr.Lit fill
                && (fill.kind() == Expr.LitKind.STRING || fill.kind() == Expr.LitKind.NUMBER))
        {
            String f = fill.value() instanceof Number n ? ExprCompiler.canonicalNumberText(n)
                    : String.valueOf(fill.value());
            if (f.codePointCount(0, f.length()) != 1)
            {
                throw new IllegalArgumentException("argument 'fill' of 'lpad' takes exactly one"
                        + " character, not \"" + f + "\"");
            }
        }
    }


    private static @Nullable String oneChar(TypedValue tv)
    {
        if (tv.missing() != null)
        {
            return null;
        }
        String s = text(tv);
        return s != null && s.codePointCount(0, s.length()) == 1 ? s : null;
    }

    // ------------------------------------------------------------------
    // printf
    // ------------------------------------------------------------------

    /** One conversion of a parsed format: its Java spec (e.g. {@code %02d}) and its letter. */
    record Conversion(String spec, char letter)
    {

        boolean numeric()
        {
            return letter != 's';
        }


        boolean integral()
        {
            return letter == 'd' || letter == 'x';
        }
    }


    /** A parsed format: the literal text pieces around the conversions. */
    record Format(List<String> literals, List<Conversion> conversions)
    {
    }

    /**
     * Parses and validates a {@code printf} format (the load-time half of §2.2): only
     * {@code %s %d %f %e %x %%}, the flags {@code 0 - + space}, a width and a precision; no
     * argument index ({@code %1$s}), no {@code %n}, no {@code %t…}. Each conversion is also
     * formatted once with a sample value under {@link Locale#ROOT}, so a flag combination Java
     * refuses ({@code %-05d}, a precision on {@code %d}) is refused here rather than per row.
     *
     * @param format
     *            the format literal
     * @return the parsed format
     * @throws IllegalArgumentException
     *             naming the offending conversion
     */
    static Format parse(String format)
    {
        List<String> literals = new ArrayList<>();
        List<Conversion> conversions = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int i = 0;
        int previous = -1;
        while (i < format.length())
        {
            // every step consumes at least one character; one that did not would loop forever
            if (i <= previous)
            {
                throw new IllegalStateException(
                        "printf format \"" + format + "\": parse made no progress at " + i);
            }
            previous = i;
            char ch = format.charAt(i);
            if (ch != '%')
            {
                text.append(ch);
                i++;
                continue;
            }
            if (i + 1 < format.length() && format.charAt(i + 1) == '%')
            {
                text.append('%');
                i += 2;
                continue;
            }
            int start = i++;
            while (i < format.length() && "0-+ ".indexOf(format.charAt(i)) >= 0)
            {
                i++;
            }
            while (i < format.length() && Character.isDigit(format.charAt(i)))
            {
                i++;
            }
            if (i < format.length() && format.charAt(i) == '.')
            {
                i++;
                int digits = i;
                while (i < format.length() && Character.isDigit(format.charAt(i)))
                {
                    i++;
                }
                if (i == digits)
                {
                    throw new IllegalArgumentException("printf format \"" + format
                            + "\": a precision needs digits after the '.' in "
                            + format.substring(start, Math.min(i + 1, format.length())));
                }
            }
            if (i >= format.length())
            {
                throw new IllegalArgumentException("printf format \"" + format
                        + "\" ends inside the conversion " + format.substring(start));
            }
            char letter = format.charAt(i++);
            String spec = format.substring(start, i);
            if ("sdfex".indexOf(letter) < 0)
            {
                throw new IllegalArgumentException("printf format \"" + format
                        + "\": unsupported conversion " + spec + " — printf accepts %s %d %f %e"
                        + " %x %% with the flags 0 - + space, a width and a precision (no"
                        + " argument index, no %n, no %t)");
            }
            Conversion conversion = new Conversion(spec, letter);
            try
            {
                try (java.util.Formatter probe = new java.util.Formatter(Locale.ROOT))
                {
                    probe.format(spec, sample(conversion));
                }
            }
            catch (IllegalFormatException bad)
            {
                IllegalArgumentException error = new IllegalArgumentException(
                        "printf format \"" + format + "\": the conversion " + spec
                                + " is not valid (" + bad.getMessage() + ")");
                error.initCause(bad);
                throw error;
            }
            literals.add(text.toString());
            text.setLength(0);
            conversions.add(conversion);
        }
        literals.add(text.toString());
        return new Format(List.copyOf(literals), List.copyOf(conversions));
    }


    private static Object sample(Conversion c)
    {
        return switch (c.letter())
        {
        case 'd', 'x' -> 0L;
        case 'f', 'e' -> 0.0d;
        default -> "";
        };
    }


    /**
     * The load-time check of a {@code printf} call's bound arguments (§3.1: a compiler load error
     * through the static-string seam, armed today): the format is a string literal, its conversions
     * are the supported subset, the argument count equals the conversion count, a string literal
     * never stands at a numeric conversion ({@code %d %f %e %x}), and a non-integral number literal
     * never stands at an integral one ({@code %d %x} — review round 1, lane A L4).
     *
     * @param bound
     *            the bound arguments — the format first, then the values (collector form)
     * @throws IllegalArgumentException
     *             naming the defect
     */
    static void validateCall(List<? extends @Nullable Expr> bound)
    {
        Expr formatArg = bound.isEmpty() ? null : bound.get(0);
        if (!(formatArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING))
        {
            throw new IllegalArgumentException("argument 'format' of 'printf' takes a string"
                    + " literal, not a computed value — a format error must fail at load, not per"
                    + " row");
        }
        Format format = parse(String.valueOf(lit.value()));
        int args = bound.size() - 1;
        if (args != format.conversions().size())
        {
            throw new IllegalArgumentException(
                    "printf format \"" + lit.value() + "\" has " + format.conversions().size()
                            + " conversion(s) but the call passes " + args + " argument(s)");
        }
        for (int k = 0; k < args; k++)
        {
            Conversion c = format.conversions().get(k);
            if (c.numeric() && bound.get(k + 1) instanceof Expr.Lit arg
                    && arg.kind() == Expr.LitKind.STRING)
            {
                throw new IllegalArgumentException("printf conversion " + c.spec()
                        + " takes a number, not the string literal \"" + arg.value() + "\"");
            }
            if (c.integral() && bound.get(k + 1) instanceof Expr.Lit arg
                    && arg.kind() == Expr.LitKind.NUMBER && arg.value() instanceof Number n
                    && Double.compare(n.doubleValue(), Math.rint(n.doubleValue())) != 0)
            {
                throw new IllegalArgumentException(
                        "printf conversion " + c.spec() + " takes an integral number, not "
                                + arg.value() + " — printf never truncates");
            }
        }
    }


    /**
     * The load-time check of a {@code put} / {@code putn} call (EL3, the static-string seam as
     * {@code printf}'s): the format a string literal holding exactly one supported conversion and
     * no other text (EL3-P1); for {@code putn} a numeric conversion and no string literal value;
     * then printf's literal-argument rules ({@link #validateCall}).
     *
     * @param function
     *            {@link #PUT} or {@link #PUTN}
     * @param bound
     *            the bound arguments — the value, then the format
     * @throws IllegalArgumentException
     *             naming the defect
     */
    static void validatePutCall(String function, List<? extends @Nullable Expr> bound)
    {
        boolean numericOnly = PUTN.equals(function);
        Expr value = bound.isEmpty() ? null : bound.get(0);
        Expr formatArg = bound.size() < 2 ? null : bound.get(1);
        if (!(formatArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING))
        {
            throw new IllegalArgumentException("argument 'format' of '" + function + "' takes a"
                    + " string literal, not a computed value — a format error must fail at load,"
                    + " not per row");
        }
        Format format = parse(String.valueOf(lit.value()));
        if (format.conversions().size() != 1
                || !format.literals().stream().allMatch(String::isEmpty))
        {
            throw new IllegalArgumentException(function + " format \"" + lit.value()
                    + "\" must be exactly one conversion — compose text with printf(…) or"
                    + " concat(…)");
        }
        if (numericOnly && !format.conversions().get(0).numeric())
        {
            // a message, not a format: the conversions are named, never applied
            throw new IllegalArgumentException(
                    "putn takes a numeric format (" + NUMERIC_CONVERSIONS + ") — for text use put");
        }
        if (numericOnly && value instanceof Expr.Lit v && v.kind() == Expr.LitKind.STRING)
        {
            throw new IllegalArgumentException(
                    "putn takes a numeric value, not the string literal \"" + v.value()
                            + "\" — for text use put");
        }
        List<@Nullable Expr> printfArgs = new ArrayList<>(2);
        printfArgs.add(formatArg);
        printfArgs.add(value);
        validateCall(printfArgs);
    }


    /**
     * {@code put(x, format)} / {@code putn(x, format)} over vectors (EL3):
     * {@code printf(format, x)} — the format validated at load ({@link #validatePutCall}), so
     * {@code putn}'s numeric-only rule is printf's own per row (a text cell at a numeric conversion
     * is the computed {@code MIS}).
     *
     * @param rowCount
     *            the run's row count
     * @param x
     *            the value
     * @param format
     *            the one-conversion format
     * @return the per-row text; a missing {@code x} is that missing; a value the conversion cannot
     *         take, the computed missing
     */
    public static Vector put(int rowCount, Vector x, Vector format)
    {
        return printf(rowCount, format, List.of(x));
    }


    /**
     * {@code printf(format, args…)} over vectors.
     *
     * @param rowCount
     *            the run's row count
     * @param format
     *            the format (a string literal, validated at load; re-parsed here once per call)
     * @param args
     *            the values, one per conversion
     * @return the per-row text; a missing argument makes the row that missing (two distinct
     *         missings: MIS, D86a); a value a numeric conversion cannot take, the computed missing
     */
    public static Vector printf(int rowCount, Vector format, List<Vector> args)
    {
        TypedValue ft = format.value(0);
        String formatText = ft.missing() != null ? null : text(ft);
        if (formatText == null)
        {
            return new ComputedVector(rowCount, DataValueType.STRING,
                    _ -> ScalarSemantics.computedMissing());
        }
        Format parsed = parse(formatText);
        if (parsed.conversions().size() != args.size())
        {
            throw new IllegalArgumentException(
                    "printf format \"" + formatText + "\" has " + parsed.conversions().size()
                            + " conversion(s) but the call passes " + args.size() + " argument(s)");
        }
        return new ComputedVector(rowCount, DataValueType.STRING,
                row -> formatRow(parsed, args, row));
    }


    private static Object formatRow(Format parsed, List<Vector> args, int row)
    {
        TypedValue[] values = new TypedValue[args.size()];
        MissingValue missing = null;
        IDataValue missingCell = null;
        boolean several = false;
        for (int k = 0; k < values.length; k++)
        {
            values[k] = args.get(k).value(row);
            MissingValue m = values[k].missing();
            if (m != null)
            {
                if (missing == null)
                {
                    missing = m;
                    missingCell = values[k].cell();
                }
                else if (missing != m)
                {
                    several = true;
                }
            }
        }
        if (missing != null)
        {
            // D36 / D85c: a missing argument makes the result that missing; D86a: two or more
            // distinct identities collapse to MIS.
            return several || missingCell == null ? ScalarSemantics.computedMissing() : missingCell;
        }
        StringBuilder out = new StringBuilder(parsed.literals().get(0));
        for (int k = 0; k < values.length; k++)
        {
            Conversion c = parsed.conversions().get(k);
            Object argument = argument(c, values[k]);
            if (argument == null)
            {
                return ScalarSemantics.computedMissing();
            }
            out.append(String.format(Locale.ROOT, c.spec(), argument));
            out.append(parsed.literals().get(k + 1));
        }
        return out.toString();
    }


    /** The Java argument for one conversion, or {@code null} when the value cannot take it. */
    private static @Nullable Object argument(Conversion c, TypedValue tv)
    {
        if (!c.numeric())
        {
            return text(tv);
        }
        // A present non-number (a character cell "3", a boolean) or, at %d / %x, a non-integral
        // number: no load check could see a column argument's value, so a data problem — the
        // computed missing (§2.2), never the (long) d truncation.
        if (c.integral())
        {
            Long value = integral(tv);
            // %x of a negative value would print the two's complement (ffff…ff for -1): a
            // computed missing instead (review round 1, lane A L3).
            return value != null && c.letter() == 'x' && value < 0 ? null : value;
        }
        return number(tv);
    }


    /**
     * A present number's RAW value (review round 1, lane C F4, D84: a value is read raw, never
     * through the NCL cleaning that only its TEXT goes through), or {@code null}.
     */
    private static @Nullable Double number(TypedValue tv)
    {
        IDataValue cell = tv.sourceCell();
        if (cell != null)
        {
            DataValueType t = cell.getType();
            if (t != DataValueType.LONG && t != DataValueType.DOUBLE)
            {
                return null;
            }
            double d = cell.getValueAsDouble();
            return Double.isNaN(d) ? null : d;
        }
        // a carrier without a source cell holds a present payload (NF §1)
        return tv.present() instanceof Number n ? n.doubleValue() : null;
    }


    /**
     * A present integral number as a {@code long}: a LONG exactly (beyond 2^53 included); a DOUBLE
     * when it is integral within the engine's tolerance
     * ({@link ScalarSemantics#numericEquals}{@code (d, rint(d))} on the raw value — the D84
     * precedent), as {@code rint(d)}; else {@code null}.
     */
    static @Nullable Long integral(TypedValue tv)
    {
        if (tv.missing() != null)
        {
            return null;
        }
        IDataValue cell = tv.sourceCell();
        Object raw = cell != null ? cell.getValue() : tv.present();
        if (cell != null && cell.getType() == DataValueType.LONG && raw instanceof Number n)
        {
            return n.longValue();
        }
        if (raw instanceof Long || raw instanceof Integer)
        {
            return ((Number) raw).longValue();
        }
        Double d = number(tv);
        if (d == null || !Double.isFinite(d))
        {
            return null;
        }
        double whole = Math.rint(d);
        if (!ScalarSemantics.numericEquals(d, whole) || whole < -0x1p63 || whole >= 0x1p63)
        {
            return null;
        }
        return (long) whole;
    }
}
