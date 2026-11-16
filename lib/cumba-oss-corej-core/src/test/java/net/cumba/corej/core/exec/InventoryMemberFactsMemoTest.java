package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link InventoryMemberFacts.Memo#record}: the first record of a member answers the facts it
 * recorded, a later one the facts already held (the first thread's); with the memo switched off
 * through the seam nothing is recorded and {@code null} answered (the caller reads the table as
 * before). A {@code null} column name is no column of a member.
 */
class InventoryMemberFactsMemoTest
{

    @AfterEach
    void memoOn()
    {
        // the seam is static and Pitest reuses worker JVMs: never leave it off
        InventoryMemberFacts.disabledForTests(false);
    }


    /** A fresh inventory per test, so the weak memo starts empty for it. */
    private static DatasetResolver.WithInventory inventory(IDataTable ae)
    {
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return "ae".equalsIgnoreCase(name) ? ae : null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return Set.of("ae");
            }
        };
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("ae").col("DOMAIN", "AE").col("AETERM", "x").build();
    }


    @Test
    void theFirstRecordAnswersItsFactsAndALaterOneTheHeldFacts()
    {
        IDataTable ae = ae();
        DatasetResolver.WithInventory inv = inventory(ae);
        InventoryMemberFacts.Memo memo = InventoryMemberFacts.memo(inv);
        InventoryMemberFacts.Facts first = memo.record("ae", ae);
        assertNotNull(first);
        assertEquals(InventoryMemberFacts.of(ae, inv), first);
        assertSame(first, memo.recorded("ae"));
        assertSame(first, InventoryMemberFacts.memo(inv).record("ae", ae()),
                "a later record answers the facts already held");
    }


    @Test
    void theSeamSwitchesTheMemoOff()
    {
        InventoryMemberFacts.disabledForTests(true);
        assertFalse(InventoryMemberFacts.enabled());
        IDataTable ae = ae();
        DatasetResolver.WithInventory inv = inventory(ae);
        assertFalse(InventoryMemberFacts.tracks(inv, "ae"));
        InventoryMemberFacts.Memo memo = InventoryMemberFacts.memo(inv);
        assertNull(memo.record("ae", ae));
        assertNull(memo.recorded("ae"));
        InventoryMemberFacts.disabledForTests(false);
        assertTrue(InventoryMemberFacts.tracks(inv, "ae"), "control: back on");
    }


    @Test
    void aNullNameIsNoColumn()
    {
        InventoryMemberFacts.Facts facts = new InventoryMemberFacts.Facts("AE", "AE", "AE", null,
                List.of(), false);
        assertFalse(facts.hasColumn(null));
    }
}
