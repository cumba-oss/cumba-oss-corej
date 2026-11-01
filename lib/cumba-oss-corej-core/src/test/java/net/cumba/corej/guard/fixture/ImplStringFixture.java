package net.cumba.corej.guard.fixture;

/**
 * {@code ImplReferenceScanSelfTest}'s third spelling: the implementation package as a string
 * constant — what a reflective {@code Class.forName} would name; it compiles with impl off the
 * classpath, and only the binary form in the constant pool shows it.
 */
public final class ImplStringFixture
{

    private ImplStringFixture()
    {
    }


    /**
     * A class name as text.
     *
     * @return the name
     */
    public static String name()
    {
        return "net.cumba.datatable.impl.Probe";
    }
}
