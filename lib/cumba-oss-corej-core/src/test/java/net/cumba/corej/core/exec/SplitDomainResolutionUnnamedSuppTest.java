package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link SplitDomainResolution#suppMergeSources} for a split member ({@code LBCH} of {@code LB}): a
 * family member whose table carries no metadata name cannot be the {@code SUPP<m>} of another
 * member (D12), so it is kept as a source — never excluded for want of a name.
 */
class SplitDomainResolutionUnnamedSuppTest
{

    @Test
    void anUnnamedFamilyMemberIsKeptAsASource()
    {
        IDataTable lbch = MockTable.of().name("LBCH").col("DOMAIN", "LB").col("USUBJID", "S1")
                .build();
        IDataTable supp = MockTable.of().col("RDOMAIN", "LB").col("USUBJID", "S1")
                .col("QNAM", "LBX").col("QVAL", "y").build();
        assertNull(supp.getMetaData().getName(), "premise: the SUPP table carries no name");
        DatasetResolver.WithInventory inv = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return "LBCH".equalsIgnoreCase(name) ? lbch
                        : "SUPPLB".equalsIgnoreCase(name) ? supp : null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return new LinkedHashSet<>(List.of("LBCH", "SUPPLB"));
            }
        };
        List<IDataTable> sources = SplitDomainResolution.suppMergeSources(inv, lbch, "LBCH", "LB",
                null);
        assertEquals(1, sources.size(), sources::toString);
        assertSame(supp, sources.get(0));
    }
}
