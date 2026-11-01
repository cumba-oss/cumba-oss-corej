package net.cumba.corej.guard.fixture;

/**
 * {@code ImplReferenceScanSelfTest}'s package-reference fixture: the implementation PACKAGE itself
 * named in a comment, no class after it — {@link net.cumba.datatable.impl}.
 *
 * <p>
 * Nothing of it reaches the class file, so only the source scan can see it, and only when it
 * matches the package as a whole name, not only as a prefix that a dot and a class name follow.
 * </p>
 *
 * @see net.cumba.datatable.impl
 */
public final class ImplPackageLinkFixture
{

    private ImplPackageLinkFixture()
    {
    }
}
