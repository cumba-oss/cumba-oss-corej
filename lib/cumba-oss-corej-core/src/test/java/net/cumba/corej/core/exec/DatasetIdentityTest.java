package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * The dataset-identity statics ({@link DatasetIdentity}): the {@code --} dataset-name wildcard (Fix
 * #33's SUPP/SQAP parent-prefix substitution), the domain prefix ({@code DOMAIN} column over the
 * unsplit table name) and the per-dataset variable template. Moved with the statics from the
 * retired operation executor's tests in runbook W8 ({@code PLAN-retire-operation-surface}); the
 * claims are unchanged.
 */
class DatasetIdentityTest
{

    @Test
    void testResolveWildcard_nullDomain()
    {
        IDataTable table = MockTable.of().col("X", "1").name("AE").build();
        assertNull(DatasetIdentity.resolveWildcard(null, table));
    }


    @Test
    void testResolveWildcard_noDashDash()
    {
        IDataTable table = MockTable.of().col("X", "1").name("AE").build();
        assertEquals("DM", DatasetIdentity.resolveWildcard("DM", table));
    }


    @Test
    void testResolveWildcard_withDashDash()
    {
        IDataTable table = MockTable.of().col("X", "1").name("AE").build();
        assertEquals("SUPPAE", DatasetIdentity.resolveWildcard("SUPP--", table));
    }


    @Test
    void testResolveWildcard_nullTableName()
    {
        IDataTable table = MockTable.of().col("X", "1").build(); // no name set
        assertEquals("SUPP--", DatasetIdentity.resolveWildcard("SUPP--", table));
    }


    @Test
    void resolveWildcard_suppPrimaryTable_substitutesParentPrefix()
    {
        // Table is named "SUPPAE" (a SUPP primary). The "SUPP--" template must resolve to
        // "SUPPAE" using the parent-prefix "AE" — not "SUPPSUPPAE".
        IDataTable suppae = MockTable.of().col("X", "1").name("SUPPAE").build();
        assertEquals("SUPPAE", DatasetIdentity.resolveWildcard("SUPP--", suppae));
    }


    @Test
    void resolveWildcard_sqapPrimary_substitutesParentPrefix()
    {
        IDataTable sqap = MockTable.of().col("X", "1").name("SQAPAP").build();
        assertEquals("SQAPAP", DatasetIdentity.resolveWildcard("SQAP--", sqap));
    }


    @Test
    void resolveWildcard_suppNoSuffix_passedThrough()
    {
        // Length 4 means tableName is just "SUPP" with nothing after — no parent prefix to
        // extract, so the literal-substitution branch runs.
        IDataTable supp = MockTable.of().col("X", "1").name("SUPP").build();
        assertEquals("SUPPSUPP", DatasetIdentity.resolveWildcard("SUPP--", supp));
    }


    @Test
    void domainPrefix_fromDomainColumn()
    {
        IDataTable t = MockTable.of().col("DOMAIN", "AE", "AE").name("AE1").build();
        assertEquals("AE", DatasetIdentity.domainPrefix(t));
    }


    @Test
    void domainPrefix_fallback_unsplitTableName()
    {
        // No DOMAIN column → falls back to SplitDatasets.unsplitName("LB1") → "LB".
        IDataTable t = MockTable.of().col("USUBJID", "S").name("LB1").build();
        assertEquals("LB", DatasetIdentity.domainPrefix(t));
    }


    @Test
    void domainPrefix_nullTable_returnsEmpty()
    {
        assertEquals("", DatasetIdentity.domainPrefix(null));
    }


    @Test
    void domainPrefix_emptyName_returnsEmpty()
    {
        // No DOMAIN column, no name on the table → returns "".
        IDataTable t = MockTable.of().col("X", "1").build();
        assertEquals("", DatasetIdentity.domainPrefix(t));
    }


    @Test
    void resolveTemplate_nullTemplate()
    {
        IDataTable t = MockTable.of().col("X", "1").name("AE").build();
        assertNull(DatasetIdentity.resolveTemplate(null, t));
    }


    @Test
    void resolveTemplate_noWildcard_passedThrough()
    {
        IDataTable t = MockTable.of().col("X", "1").name("AE").build();
        assertEquals("AESEQ", DatasetIdentity.resolveTemplate("AESEQ", t));
    }


    @Test
    void resolveTemplate_substitutesFromDomainColumn()
    {
        IDataTable t = MockTable.of().col("DOMAIN", "AE").name("AE1").build();
        assertEquals("AESEQ", DatasetIdentity.resolveTemplate("--SEQ", t));
    }


    /**
     * CJ-2 W6 (NULLEMPTY): a dataset that is no supplemental names no family, and a row-0 value
     * that is missing is no value — both {@code null}, never a blank name.
     */
    @Test
    void noFamilyAndNoRowZeroValueAreNull()
    {
        IDataTable ae = RealTables.of("AE").str("RDOMAIN", "AE").build();
        assertNull(DatasetIdentity.suppFamilyKey(ae));
        IDataTable missing = RealTables.of("SUPPAE").lng("N", (Long) null).str("RDOMAIN", "AE")
                .build();
        assertNull(DatasetIdentity.firstRowValue(missing, "N"));
        assertEquals("SUPPAE", DatasetIdentity.suppFamilyKey(missing),
                "the control: a supplemental with an RDOMAIN keys its family");
    }


    /**
     * {@code PLAN-engine-gap-model-column-order-supp-relrec} MCO-T4b: a data set the SDTM Model
     * names has no {@code DOMAIN} variable at any version, so a {@code DOMAIN} cell never makes it
     * a split of the cell's domain — the scope identity asks the shared reader's predicate
     * ({@code DomainOfHead.namedByTheModel}). Data sets the Model does not name keep the cell.
     */
    @Test
    void aDomainCellNeverReIdentifiesADatasetTheModelNames()
    {
        IDataTable relrec = RealTables.of("RELREC").str("STUDYID", "S1").str("DOMAIN", "AE")
                .str("RDOMAIN", "AE").build();
        assertEquals("RELREC", DatasetIdentity.unsplitNameFromData(relrec));
        IDataTable suppae = RealTables.of("SUPPAE").str("STUDYID", "S1").str("DOMAIN", "AE")
                .str("RDOMAIN", "AE").build();
        assertEquals("SUPPAE", DatasetIdentity.unsplitNameFromData(suppae),
                "SUPP + RDOMAIN, not the cell");
        IDataTable pooldef = RealTables.of("POOLDEF").str("STUDYID", "S1").str("DOMAIN", "DM")
                .build();
        assertEquals("POOLDEF", DatasetIdentity.unsplitNameFromData(pooldef));
        IDataTable lbhe = RealTables.of("LBHE").str("STUDYID", "S1").str("DOMAIN", "LB").build();
        assertEquals("LB", DatasetIdentity.unsplitNameFromData(lbhe),
                "a real split keeps its cell");
        IDataTable dr = RealTables.of("DR").str("STUDYID", "S1").str("DOMAIN", "XX").build();
        assertEquals("XX", DatasetIdentity.unsplitNameFromData(dr), "DR lists DOMAIN");
    }
}
