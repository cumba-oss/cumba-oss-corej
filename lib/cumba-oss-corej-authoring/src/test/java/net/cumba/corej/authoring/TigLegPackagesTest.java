package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-tig-standard-runs} TX-D7 / PN-C11 — the per-leg TIG package identity.
 */
class TigLegPackagesTest
{

    @Test
    void aTigBindingNamesItsLegsPackageStandard()
    {
        assertEquals("TIG-SDTM", TigLegPackages.packageStandard("TIG", "SDTM"));
        assertEquals("TIG-SEND", TigLegPackages.packageStandard("tig", " send "));
        assertEquals("TIG-CDASH", TigLegPackages.packageStandard("TIG", "CDASH"));
        assertEquals("TIG-ADAM", TigLegPackages.packageStandard("TIG", "ADaM"));
        assertNull(TigLegPackages.packageStandard("TIG", null), "a TIG rule names its leg");
        assertNull(TigLegPackages.packageStandard("TIG", "XYZ"), "an unknown leg has no package");
        // any other standard is its own package standard, Substandard or not
        assertEquals("SDTMIG", TigLegPackages.packageStandard("SDTMIG", null));
        assertEquals("SENDIG-DART", TigLegPackages.packageStandard("SENDIG-DART", "X"));
    }


    @Test
    void theLegOfALegPackageStandard()
    {
        assertEquals("sdtm", TigLegPackages.legOf("TIG-SDTM"));
        assertEquals("adam", TigLegPackages.legOf("tig-adam"));
        assertNull(TigLegPackages.legOf("TIG"), "no all-legs package");
        assertNull(TigLegPackages.legOf("TIG-XYZ"));
        assertNull(TigLegPackages.legOf("SENDIG-DART"));
        assertNull(TigLegPackages.legOf(null));
        assertTrue(TigLegPackages.isTig(" Tig "));
        assertFalse(TigLegPackages.isTig("TIG-SDTM"), "a package token is no authored name");
    }
}
