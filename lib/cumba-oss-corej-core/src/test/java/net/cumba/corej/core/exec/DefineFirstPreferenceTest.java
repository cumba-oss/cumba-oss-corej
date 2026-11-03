package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The run's {@code corej.defineFirst} preference, out of {@code AdamDataStructureDetector} since
 * PLAN-metadata-store-split D7 (the case moved from {@code AdamDataStructureDetectorTest}).
 */
class DefineFirstPreferenceTest
{

    /**
     * Fix #154: the {@code corej.defineFirst} default flipped to {@code true}, and the property is
     * an <b>opt-out</b> — only an explicit {@code false} turns it off, unlike
     * {@link Boolean#getBoolean} which the three call sites used before.
     */
    @Test
    void defaultsToTrueAndIsOptOut()
    {
        String saved = System.getProperty(DefineFirstPreference.PROPERTY);
        try
        {
            System.clearProperty(DefineFirstPreference.PROPERTY);
            assertTrue(DefineFirstPreference.get(),
                    "Fix #154: absent property must mean define-first");

            System.setProperty(DefineFirstPreference.PROPERTY, "false");
            assertFalse(DefineFirstPreference.get());
            System.setProperty(DefineFirstPreference.PROPERTY, "  FaLsE  ");
            assertFalse(DefineFirstPreference.get(), "case- and whitespace-insensitive opt-out");

            System.setProperty(DefineFirstPreference.PROPERTY, "true");
            assertTrue(DefineFirstPreference.get());
            // The asymmetry with Boolean.getBoolean, stated: garbage is NOT an opt-out.
            System.setProperty(DefineFirstPreference.PROPERTY, "yes");
            assertTrue(DefineFirstPreference.get());
            System.setProperty(DefineFirstPreference.PROPERTY, "");
            assertTrue(DefineFirstPreference.get());
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(DefineFirstPreference.PROPERTY);
            }
            else
            {
                System.setProperty(DefineFirstPreference.PROPERTY, saved);
            }
        }
    }
}
