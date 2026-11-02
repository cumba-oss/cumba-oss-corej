package net.cumba.corej.core.exec;

/**
 * Why a rule was SKIPPED because a provider read could not answer (engine-language terminal review
 * B MED-2): the STORE could not serve the question (no Library, a Library that could not be
 * consulted, a product / version / package the store does not hold, a store that answered nothing
 * for a fully resolved question), or the rule's own INPUT resolved nothing to ask (no row to
 * resolve a CT package from, a CT reference or version the data does not carry). Carried on
 * {@code RuleExecutionResult.getProviderSkipCause()} (a Lombok getter, no javadoc target) so a
 * consumer — the {@code #library-ref} scenario rescue — decides on the cause instead of on the
 * status message's words: only a store that cannot serve a scenario aborts it; a rule whose input
 * resolved nothing ran on data the store served, and not executing is its answer.
 */
public enum ProviderSkipCause
{

    /** The store could not serve what the rule asked. */
    STORE_UNSERVABLE,

    /** The rule's input resolved nothing to ask the store. */
    INPUT_UNRESOLVED
}
