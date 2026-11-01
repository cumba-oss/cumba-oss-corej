package net.cumba.corej.guard.fixture;

/**
 * {@code ImplReferenceScanSelfTest}'s second spelling: a fully-qualified static call in a method
 * that never runs — no import, no field, only the call site's constant-pool entry.
 */
public final class ImplStaticCallFixture
{

    private ImplStaticCallFixture()
    {
    }


    /**
     * Never called.
     *
     * @return the factory
     */
    public static Object neverRun()
    {
        return net.cumba.datatable.impl.databuffer.DataBufferFactory.get();
    }
}
