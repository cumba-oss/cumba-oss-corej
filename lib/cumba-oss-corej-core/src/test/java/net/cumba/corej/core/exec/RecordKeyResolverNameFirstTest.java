package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.ExecCalls.oneArgumentPrefix;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.exec.RecordKeyResolver.KeySource;
import net.cumba.corej.core.exec.RecordKeyResolver.RowKeySpec;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link RecordKeyResolver}'s structural tier asks the dataset's NAME first: a {@code SUPPAE}
 * carrying a {@code DOMAIN} column of its parent ({@code AE}) is still keyed as a supplemental
 * dataset, never as its parent's domain.
 */
class RecordKeyResolverNameFirstTest
{

    @Test
    void theNameDecidesTheStructuralShapeBeforeTheDomain()
    {
        IDataTable table = MockTable.of().col("STUDYID", "S").col("DOMAIN", "AE")
                .col("RDOMAIN", "AE").col("USUBJID", "S1").col("IDVAR", "AESEQ")
                .col("IDVARVAL", "3").col("QNAM", "AESOSP").col("QVAL", "Y").name("SUPPAE").build();
        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "SUPPAE",
                FindingKeyMode.DEFINE, null, null, _ -> null, "R1");
        assertEquals(KeySource.STRUCTURAL, spec.source());
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL", "QNAM"),
                spec.columns().stream().map(RecordKeyResolver.KeyColumn::name).toList());
    }
}
