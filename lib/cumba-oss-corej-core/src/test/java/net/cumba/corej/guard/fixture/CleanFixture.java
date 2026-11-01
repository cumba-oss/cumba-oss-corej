package net.cumba.corej.guard.fixture;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.view.OverlayDataTable;

/**
 * {@code ImplReferenceScanSelfTest}'s clean fixture: contract types only (the datatable contract
 * module, its {@code view} package included) and two near misses,
 * {@code "net.cumba.datatable.view."} and a longer package name that merely starts like the
 * implementation's — neither scan may flag it.
 */
public final class CleanFixture
{

    private CleanFixture()
    {
    }


    /**
     * A contract-only method.
     *
     * @return an empty overlay
     */
    public static IDataTable table()
    {
        return OverlayDataTable.empty("CLEAN", "contract only", 0);
    }


    /**
     * A contract package as text.
     *
     * @return the name
     */
    public static String name()
    {
        return "net.cumba.datatable.view.UnionDataTable";
    }


    /**
     * A package whose name only starts like the implementation's ({@code ...impl} plus letters).
     *
     * @return the name
     */
    public static String longerName()
    {
        return "net.cumba.datatable.implementation.Probe";
    }
}
