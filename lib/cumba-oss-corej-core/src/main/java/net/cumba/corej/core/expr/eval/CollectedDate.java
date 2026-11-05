package net.cumba.corej.core.expr.eval;

import java.util.Objects;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * ⭐ A collected date that has <b>no ISO-8601 text</b> — the value object the collected-date reader
 * ({@code date(x, format=…)}, {@code time(x, format=…)}, {@code date_from_parts(…)}) hands back for
 * a value it cannot render as ISO text ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-D1,
 * owner DS-Q4: (i-a) and (ii-a)).
 *
 * <p>
 * Two states, never a third:
 * </p>
 * <ul>
 * <li>{@link State#UNREADABLE} — not a value of the declared format: a misspelt month
 * ({@code 15-JNA-2020}), a wrong shape ({@code 5-JAN-2020}), or a value of another format, ISO text
 * included ({@code 2020-01-15} read with {@code format="DD-MON-YYYY"} — DS-Q4 (i-a): one meaning
 * per call). Not valid, not complete, not partial; its hull is unbounded (value-semantics D26 /
 * D96c: an unreadable string is a value, never a {@code MissingValue}), so the four orderings
 * answer false and {@code !=} fires (H1b).</li>
 * <li>{@link State#FULLY_UNKNOWN} — every part an unknown-part token ({@code UN-UNK-UNKN}): valid
 * and partial, never complete, and unpositionable (DS-Q4 (ii-a)). ISO text has no carrier for it
 * (IV2 refuses a value with no component, {@code -----}), which is why this object exists: the ISO
 * reader never sees it, so no ISO path changes.</li>
 * </ul>
 *
 * <p>
 * ⛔ <b>An identity, never a token string</b> (memory <i>string identity token leaks</i>, the
 * {@link Primitives.MissingMember} precedent): record equality keeps two distinct bad values
 * distinct, and the object is equal to no {@link String}. {@link #toString()} is the collected text
 * itself, so wherever the value is shown it reads as what was collected, and there is no token that
 * could leak or that a present value could spell.
 * </p>
 *
 * <p>
 * ⛔ <b>Only the consumers that recognise it ever receive it.</b> The compiler admits a collected
 * conversion in exactly the positions whose consumer reads this object before any string read — an
 * operand of a date / time comparison, the probe of a temporal membership, and the {@code x} of
 * {@code is_valid_date}, {@code is_complete_date}, {@code is_partial_date},
 * {@code earliest_possible} and {@code latest_possible} — and refuses every other position at load
 * ({@code ExprCompiler.collectedPositionRefusal}). Isolation is a property of construction, not of
 * every reader remembering.
 * </p>
 *
 * @param original
 *            the collected text as it was read
 * @param state
 *            why it has no ISO text
 */
public record CollectedDate(String original, State state)
{

    /** Why a collected value has no ISO-8601 text. */
    public enum State
    {
        /** Not a value of the declared format. */
        UNREADABLE,
        /** Every date part an unknown-part token: valid, partial, unpositionable. */
        FULLY_UNKNOWN
    }

    /**
     * @param original
     *            the collected text
     * @param state
     *            its state
     */
    public CollectedDate
    {
        Objects.requireNonNull(original, "original");
        Objects.requireNonNull(state, "state");
    }


    /**
     * The collected value a cell carries, or {@code null} for every other cell — the one test every
     * recognising consumer runs before it reads the cell's text.
     *
     * @param cell
     *            a cell
     * @return the collected value, or {@code null}
     */
    public static @Nullable CollectedDate of(IDataValue cell)
    {
        return cell.getValue() instanceof CollectedDate c ? c : null;
    }


    /** Whether the value is valid: only a fully unknown one is. */
    public boolean valid()
    {
        return state == State.FULLY_UNKNOWN;
    }


    /** Whether the value is partial: only a fully unknown one is. */
    public boolean partial()
    {
        return state == State.FULLY_UNKNOWN;
    }


    /** The collected text — what a report shows. */
    @Override
    public String toString()
    {
        return original;
    }

}
