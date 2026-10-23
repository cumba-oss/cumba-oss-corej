package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeVariableSource#localQualifier} — whether a bare column is delivered as a SUPP
 * qualifier of the PRIMARY dataset. Real tables ({@link RealTables}) and the test kit's
 * {@link MockTable} only.
 */
class ScopeVariableSourceTest
{

    private static final IDataTable SUPPAE = RealTables.of("SUPPAE").str("RDOMAIN", "AE")
            .str("USUBJID", "S1").str("IDVAR", "AESEQ").str("IDVARVAL", "1").str("QNAM", "AETRTEM")
            .str("QVAL", "Y").build();

    private static ScopeVariableSource source(IDataTable primary, boolean suppMerge)
    {
        ScopeVariableSource src = ScopeVariableSource.of(RealTables.inventoryOf(primary, SUPPAE),
                primary, suppMerge);
        assertNotNull(src, "an inventory resolver answers qualified entries");
        return src;
    }


    /**
     * CJ-2 W5 (BOOLRET): the qualifier is delivered for the named domain's own dataset under
     * {@code Supp_Merge} — and for no primary that cannot name a domain: no merge, no dataset name,
     * or a supplemental dataset itself (which has no parent domain of its own).
     */
    @Test
    void aQualifierIsDeliveredOnlyToAPrimaryThatNamesItsDomain()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AESEQ", "1").build();
        assertTrue(source(ae, true).localQualifier("AETRTEM"), "the control: AE takes SUPPAE's");
        assertFalse(source(ae, true).localQualifier("AESOSP"), "a QNAM SUPPAE does not carry");
        assertFalse(source(ae, false).localQualifier("AETRTEM"), "Supp_Merge off");

        IDataTable nameless = MockTable.of().col("USUBJID", "S1").col("AESEQ", "1").build();
        assertFalse(source(nameless, true).localQualifier("AETRTEM"),
                "a primary without a name names no domain");

        assertFalse(source(SUPPAE, true).localQualifier("AETRTEM"),
                "a supplemental dataset has no domain of its own to qualify");
    }
}
