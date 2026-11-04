package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.function.Function;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.values.DataValueBoolean;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueLong;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ {@code PLAN-retire-untyped-resolved-view} section 2.2: the shared machinery of the six
 * {@code UntypedProjection…PinTest} classes — the behaviour record of every former consumer of the
 * untyped {@code null} projections ({@code TypedValue.resolved()}, {@code ConstVector.value},
 * {@code memberValue()}).
 *
 * <p>
 * Each pin drives its family's sites through their nearest entry with every value <b>shape</b> that
 * can reach a carrier ({@link #shapes()}: each missing kind, cell-sourced text / DOUBLE / LONG /
 * BOOLEAN cells — a DOUBLE whose cleaned text differs from its raw double included — and the
 * payloads {@code Number}, {@code Boolean}, {@code String}, list), in both vector forms (a per-row
 * {@link ComputedVector} and a broadcast {@link ConstVector}), and renders each answer as one
 * roster line. The roster is compared with the family's committed golden file
 * ({@code src/test/resources/untyped-projection-pins/<family>.txt}) — an exact ROSTER, so a site
 * that moves for one shape reds naming the line (memory {@code count-pin-blind-to-rekey}). The
 * actual roster is always written to {@code target/untyped-projection-pins/} for review.
 * </p>
 *
 * <p>
 * The golden files were recorded at {@code cumba-corej} {@code d275606e}, before any site moved:
 * they ARE today's answers. A rendered {@code !X} is an exception of class {@code X}.
 * </p>
 */
public final class UntypedProjectionPins
{

    /** Where the golden rosters live on the test classpath. */
    private static final String GOLDEN = "/untyped-projection-pins/";

    private final String family;

    private final List<String> lines = new ArrayList<>();

    /**
     * @param aFamily
     *            the family's golden file name (without {@code .txt})
     */
    public UntypedProjectionPins(String aFamily)
    {
        family = aFamily;
    }


    /**
     * Every shape a carrier can hold, by a stable name: a cell ({@link IDataValue}, carried
     * cell-sourced) or a payload (carried as a resolved literal / computed value).
     *
     * @return the shapes, in a fixed order
     */
    public static Map<String, Object> shapes()
    {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("MIS", ScalarSemantics.computedMissing());
        m.put(".A", new DataValueMissing(MissingValue.MIS_A));
        m.put("NaN", new DataValueDouble(Double.NaN));
        m.put("cS:abc", new DataValueString("abc"));
        m.put("cS:.", new DataValueString("."));
        m.put("cS:", new DataValueString(""));
        m.put("cS:2020-01-15", new DataValueString("2020-01-15"));
        m.put("cS:10:30", new DataValueString("10:30"));
        m.put("cS:P1D", new DataValueString("P1D"));
        m.put("cD:42", new DataValueDouble(42.0));
        // its cleaned text (12 significant digits) is not its raw double
        m.put("cD:1000000.0000001", new DataValueDouble(1000000.0000001));
        m.put("cL:2020", new DataValueLong(2020L));
        m.put("cB:true", new DataValueBoolean(true));
        m.put("n:42.0", 42.0);
        m.put("n:2020L", 2020L);
        m.put("n:10L", 10L);
        m.put("b:true", true);
        m.put("s:abc", "abc");
        m.put("s:.", ".");
        m.put("s:2020-01-15", "2020-01-15");
        m.put("l:[a, b]", List.of("a", "b"));
        m.put("l:[a, .A]", List.of("a", MissingValue.MIS_A));
        m.put("l:[]", List.of());
        return m;
    }


    /** The declared type a shape's vector states. */
    public static DataValueType typeOf(Object shape)
    {
        if (shape instanceof IDataValue cell)
        {
            DataValueType t = cell.getType();
            return t == null ? DataValueType.STRING : t;
        }
        if (shape instanceof Long || shape instanceof Integer)
        {
            return DataValueType.LONG;
        }
        if (shape instanceof Number)
        {
            return DataValueType.DOUBLE;
        }
        if (shape instanceof Boolean)
        {
            return DataValueType.BOOLEAN;
        }
        return DataValueType.STRING;
    }


    /** A one-row per-row vector over the shape (a cell is carried cell-sourced). */
    public static Vector perRow(Object shape)
    {
        return rows(shape);
    }


    /** A per-row vector, one row per shape. */
    public static Vector rows(Object... shapes)
    {
        return new ComputedVector(shapes.length, typeOf(shapes[0]), r -> shapes[r]);
    }


    /** The broadcast form of the shape: {@code ConstVector.ofCell} for a cell, else {@code of}. */
    public static ConstVector constant(Object shape)
    {
        return shape instanceof IDataValue cell ? ConstVector.ofCell(typeOf(shape), cell)
                : ConstVector.of(shape);
    }


    /** The carrier of the shape's per-row form, row 0. */
    public static TypedValue carrier(Object shape)
    {
        return perRow(shape).value(0);
    }


    /**
     * Records one line per (form, shape) for {@code site}: {@code site | row:<shape> | answer} and
     * {@code site | const:<shape> | answer}.
     *
     * @param site
     *            names the site (file:method, the census line)
     * @param entry
     *            drives the site with a vector
     */
    public void each(String site, Function<Vector, @Nullable Object> entry)
    {
        for (Map.Entry<String, Object> s : shapes().entrySet())
        {
            Object shape = s.getValue();
            line(site, "row:" + s.getKey(), () -> entry.apply(perRow(shape)));
            line(site, "const:" + s.getKey(), () -> entry.apply(constant(shape)));
        }
    }


    /** As {@link #each}, driving the site with the row-0 carrier of each form. */
    public void eachCarrier(String site, Function<TypedValue, @Nullable Object> entry)
    {
        for (Map.Entry<String, Object> s : shapes().entrySet())
        {
            Object shape = s.getValue();
            line(site, "row:" + s.getKey(), () -> entry.apply(perRow(shape).value(0)));
            line(site, "const:" + s.getKey(), () -> entry.apply(constant(shape).value(0)));
        }
    }


    /** One line: the answer of {@code call}, rendered. */
    public void line(String site, String input, Callable<@Nullable Object> call)
    {
        lines.add(site + " | " + input + " | " + answer(call));
    }


    /**
     * Asserts the roster equals the golden file, line for line; the actual roster is written to
     * {@code target/untyped-projection-pins/<family>.txt} either way.
     */
    public void assertGolden() throws IOException
    {
        Path out = Path.of("target", "untyped-projection-pins", family + ".txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        List<String> golden;
        try (InputStream in = UntypedProjectionPins.class
                .getResourceAsStream(GOLDEN + family + ".txt"))
        {
            golden = in == null ? List.of()
                    : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        List<String> moved = new ArrayList<>();
        int n = Math.max(golden.size(), lines.size());
        for (int i = 0; i < n; i++)
        {
            String want = i < golden.size() ? golden.get(i) : "<none>";
            String got = i < lines.size() ? lines.get(i) : "<none>";
            if (!want.equals(got))
            {
                moved.add("line " + (i + 1) + ": golden [" + want + "] now [" + got + "]");
            }
        }
        assertEquals(List.of(), moved, family + ": a former consumer of the untyped projection"
                + " moved (" + lines.size() + " lines, roster in " + out.toAbsolutePath() + ")");
    }


    /** The rendered answer of {@code call}; an exception renders as {@code !SimpleName}. */
    public static String answer(Callable<@Nullable Object> call)
    {
        try
        {
            return render(call.call());
        }
        catch (Exception | AssertionError e)
        {
            return refusal(root(e));
        }
    }


    /**
     * The exception a site itself threw: a reflective call's {@link InvocationTargetException}, and
     * the {@link #unchecked} wrapper around one, are unwrapped to their cause.
     */
    private static Throwable root(Throwable t)
    {
        Throwable x = t;
        while (x.getCause() != null
                && (x instanceof InvocationTargetException || (x instanceof IllegalStateException
                        && x.getCause() instanceof InvocationTargetException)))
        {
            x = x.getCause();
        }
        return x;
    }


    /**
     * An exception's rendering: {@code !refusedMissing} for the refusal of a missing value at a
     * site that reads only present values — the old {@code requireNonNull}'s
     * {@link NullPointerException} or {@link TypedValue#present()}'s {@link IllegalStateException},
     * the one answer both forms give — else {@code !SimpleName}.
     */
    private static String refusal(Throwable t)
    {
        String message = t.getMessage();
        if (t instanceof NullPointerException || (t instanceof IllegalStateException
                && message != null && message.startsWith("present() of a missing value")))
        {
            return "!refusedMissing";
        }
        return "!" + t.getClass().getSimpleName();
    }


    /** A stable rendering of an answer. */
    public static String render(@Nullable Object o)
    {
        if (o == null)
        {
            return "null";
        }
        if (o instanceof BitSet b)
        {
            return "bits" + b;
        }
        if (o instanceof Vector v)
        {
            return "V" + rowsOf(v);
        }
        if (o instanceof TypedValue tv)
        {
            return tv.missing() != null ? "M(" + tv.missing() + ")"
                    : "P(" + render(tv.present()) + ")";
        }
        if (o instanceof IDataValue c)
        {
            MissingValue m = TypedValue.missingIdentityOf(c);
            return "C(" + (m != null ? "M " + m : c.getType() + " " + c.getValueAsString()) + " "
                    + simpleName(c) + ")";
        }
        if (o instanceof Primitives.MemberSet ms)
        {
            return "MS(present=" + new TreeSet<>(ms.present()) + ", missing="
                    + new TreeSet<>(ms.missing()) + ")";
        }
        if (o instanceof Collection<?> c)
        {
            List<String> items = new ArrayList<>();
            for (Object item : c)
            {
                items.add(render(item));
            }
            return "L" + items;
        }
        if (o instanceof String s)
        {
            return "s'" + s + "'";
        }
        if (o instanceof Double || o instanceof Float)
        {
            return "d" + o;
        }
        if (o instanceof Long || o instanceof Integer)
        {
            return "l" + o;
        }
        if (o instanceof Boolean)
        {
            return "b" + o;
        }
        if (o instanceof MissingValue m)
        {
            return "MV(" + m + ")";
        }
        return simpleName(o) + ":" + o;
    }


    private static String rowsOf(Vector v)
    {
        List<String> out = new ArrayList<>();
        // the pins' vectors are one row (a dataset-level answer reads row 0)
        out.add(render(v.value(0)));
        return out.toString();
    }


    private static String simpleName(Object o)
    {
        String n = o.getClass().getName();
        return n.substring(n.lastIndexOf('.') + 1);
    }


    /**
     * Invokes a (possibly private) static or instance method by name and parameter types — the pins
     * reach package-private and private site entries without widening them.
     */
    public static @Nullable Object invoke(Class<?> owner, String name, Class<?>[] types,
            @Nullable Object target, @Nullable Object... args)
        throws Exception
    {
        Method m = owner.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }


    /**
     * A checked call as an unchecked one, for the entry lambdas: an invoked method's own exception
     * is rethrown as itself, so its class renders as the answer.
     */
    public static @Nullable Object unchecked(Callable<@Nullable Object> c)
    {
        try
        {
            return c.call();
        }
        catch (RuntimeException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            // an invoked method's own exception travels as the cause; answer() renders the root
            throw new IllegalStateException(e);
        }
    }


    /** The class of {@code name}, nested classes written with {@code $}. */
    public static Class<?> type(String name) throws ClassNotFoundException
    {
        return Class.forName(name, true, UntypedProjectionPins.class.getClassLoader());
    }
}
