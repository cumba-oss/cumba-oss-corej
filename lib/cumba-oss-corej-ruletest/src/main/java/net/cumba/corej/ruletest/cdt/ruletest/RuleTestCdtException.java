package net.cumba.corej.ruletest.cdt.ruletest;

/**
 * Thrown by {@link RuleTestCdt} when an extended-CDT "scenario" file cannot be parsed. Messages
 * follow the same {@code source:line: msg} pattern as
 * {@link net.cumba.datatable.provider.cdt.CdtParseException}.
 */
public class RuleTestCdtException extends RuntimeException
{

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param aMessage
     *            the parse error, prefixed with its source location
     */
    public RuleTestCdtException(String aMessage)
    {
        super(aMessage);
    }


    /**
     * Creates the exception with the underlying failure.
     *
     * @param aMessage
     *            the parse error, prefixed with its source location
     * @param aCause
     *            the underlying failure, e.g. an included file that could not be read
     */
    public RuleTestCdtException(String aMessage, Throwable aCause)
    {
        super(aMessage, aCause);
    }
}
