package net.cumba.corej.core.expr.eval;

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
 * The dictionary key of one row's carrier when a computed vector is frozen
 * ({@link ComputedVector#storeForm}, {@code PLAN-corej-memory-footprint} §2.4 item 3). Two rows
 * share a level only when their keys are equal, and the key is <b>conservative</b>: equal keys mean
 * carriers no reader can tell apart, on any channel ({@link TypedValue#type()},
 * {@link TypedValue#missing()}, whether a source cell exists, its value, type and text), so
 * freezing can never collapse two observably different values.
 *
 * <ul>
 * <li><b>A resolved payload</b> is keyed only when it is a {@code String}, a {@code Long}, a
 * {@code Double} or a {@code Boolean} (or absent: the computed {@code MIS}); a {@code Double} on
 * its <b>raw bits</b>, so {@code -0.0} stays apart from {@code 0.0} and two NaN payloads stay
 * apart.</li>
 * <li><b>A cell-backed carrier</b> is keyed only for the exact classes {@code DataValueMissing},
 * {@code DataValueString}, {@code DataValueLong}, {@code DataValueDouble} and
 * {@code DataValueBoolean} (matched by {@code getClass() ==}, never {@code instanceof}: a subclass
 * may carry more state), each a single final value field, keyed on {@code (class, value)} — a
 * {@code DataValueDouble} on raw bits too (review LOW-8: {@code Double.equals} would merge NaN
 * payloads {@code getValueAsDouble} still tells apart).</li>
 * <li><b>Anything else</b> — a list payload, a {@code DataValueFormatted}, the engine's
 * {@code NumberCell} (whose {@code equals} compares text only) — has no key, and the vector is not
 * frozen.</li>
 * </ul>
 *
 * @param type
 *            the carrier's type
 * @param missing
 *            the carrier's missing identity, {@code null} when present
 * @param cellBacked
 *            whether the carrier has a source cell
 * @param valueClass
 *            the payload's or the source cell's exact class
 * @param value
 *            the value: the payload (a {@code Double} as its raw bits), or the cell's value
 */
record InternKey(DataValueType type, @Nullable MissingValue missing, boolean cellBacked,
        @Nullable Class<?> valueClass, @Nullable Object value)
{

    /**
     * The key of {@code tv}, or {@code null} when it is not internable.
     *
     * @param tv
     *            a row's carrier
     * @return the key, or {@code null}
     */
    static @Nullable InternKey of(TypedValue tv)
    {
        IDataValue cell = tv.sourceCell();
        if (cell == null)
        {
            Object payload = tv.resolved();
            if (payload == null)
            {
                // the computed MIS: TypedValue.resolved(type, null) is the only resolved missing
                return new InternKey(tv.type(), tv.missing(), false, null, null);
            }
            Class<?> c = payload.getClass();
            if (c == String.class || c == Long.class || c == Boolean.class)
            {
                return new InternKey(tv.type(), tv.missing(), false, c, payload);
            }
            if (c == Double.class)
            {
                return new InternKey(tv.type(), tv.missing(), false, c,
                        Double.doubleToRawLongBits((Double) payload));
            }
            return null;
        }
        Class<?> c = cell.getClass();
        Object value;
        if (c == DataValueString.class || c == DataValueLong.class || c == DataValueBoolean.class
                || c == DataValueMissing.class)
        {
            value = cell.getValue();
        }
        else if (c == DataValueDouble.class)
        {
            value = Double.doubleToRawLongBits(cell.getValueAsDouble());
        }
        else
        {
            return null;
        }
        return new InternKey(tv.type(), tv.missing(), true, c, value);
    }

}
