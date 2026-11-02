package net.cumba.corej.core.expr.eval;

import java.io.Serial;

/**
 * The typed <b>"the provider answered, but with nothing usable"</b> signal of the provider
 * capability ({@link ProviderNeed}; {@code PLAN-binding-expressions} §5.2 (c)).
 *
 * <p>
 * On the operation surface the same situation returned a {@code LIBRARY_NOT_AVAILABLE} sentinel,
 * which {@code RuleRunner}'s eager arm turned into {@code SKIPPED} (both went with the last
 * library-dependent operation in wave 4b). A function returns a {@link Vector}, and a sentinel
 * inside a vector would leak into every consumer (a membership set holding the sentinel, a
 * {@code not in} firing on every row). So a capability-carrying function that has nothing usable
 * <b>throws</b> this instead of answering its empty result — which would otherwise let
 * {@code not empty($x)} read {@code false} and the rule silently PASS.
 * </p>
 *
 * <p>
 * Exactly two places catch it:
 * </p>
 * <ul>
 * <li>{@code RuleRunner}'s eager compiled-binding arm, before the Check runs — the rule reports
 * {@code SKIPPED} with the operation arm's message, naming the function;</li>
 * <li>the {@code available(<call>)} availability gate ({@code ExprCompiler}'s argument arm for
 * {@code available}), which reads it as "not available" — the inline-in-Check route, where the
 * loader-injected {@code library_available() and available(<call>)} Precondition then SKIPs.</li>
 * </ul>
 * <p>
 * ⛔ Anywhere else it propagates, and the rule reports {@code ERROR}: loud, never a silent PASS.
 * {@code ExprCompiler}'s inline-operation plan raises it too when a provider-dependent inline
 * operation answers the sentinel, so a provider-dependent call nested inside a compiled binding is
 * gated the same way.
 * </p>
 */
public final class UnusableProviderAnswerException extends RuntimeException
{

    @Serial
    private static final long serialVersionUID = 1L;

    /** The function (or inline operation) whose answer was unusable. */
    private final String function;

    /** The provider it depends on. */
    private final ProviderNeed.Kind kind;

    /** Whether the store could not serve the read, or the rule's input resolved nothing to ask. */
    private final net.cumba.corej.core.exec.ProviderSkipCause cause;

    /**
     * A signal naming the function and its provider.
     *
     * @param aFunction
     *            the function (or inline operation) name
     * @param aKind
     *            the provider it depends on
     * @param aDetail
     *            what was unusable, for the log and the error message
     */
    public UnusableProviderAnswerException(String aFunction, ProviderNeed.Kind aKind,
            String aDetail)
    {
        this(aFunction, aKind, aDetail,
                net.cumba.corej.core.exec.ProviderSkipCause.STORE_UNSERVABLE);
    }


    /**
     * {@link #UnusableProviderAnswerException(String, ProviderNeed.Kind, String)} with the cause
     * named: {@code INPUT_UNRESOLVED} when the rule's own input resolved nothing to ask the store
     * (review B MED-2).
     *
     * @param aFunction
     *            the function whose answer was unusable
     * @param aKind
     *            the provider it depends on
     * @param aDetail
     *            what was unusable
     * @param aCause
     *            the store, or the rule's input
     */
    public UnusableProviderAnswerException(String aFunction, ProviderNeed.Kind aKind,
            String aDetail, net.cumba.corej.core.exec.ProviderSkipCause aCause)
    {
        super(aFunction + ": " + aDetail);
        function = aFunction;
        kind = aKind;
        cause = aCause;
    }


    /**
     * Whether the store could not serve the read, or the rule's input resolved nothing to ask.
     *
     * @return the cause
     */
    public net.cumba.corej.core.exec.ProviderSkipCause skipCause()
    {
        return cause;
    }


    /**
     * The function (or inline operation) whose answer was unusable.
     *
     * @return the function name
     */
    public String function()
    {
        return function;
    }


    /**
     * The provider the function depends on.
     *
     * @return the provider kind
     */
    public ProviderNeed.Kind kind()
    {
        return kind;
    }

}
