package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.ChildMergeSpec;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (NULL / LOGIC / NC-METHOD): {@link ChildEntries}' entry choice and pointer-token view —
 * the {@code Child} entry naming the primary wins over the first one, by exact name and by a
 * trailing-{@code --} template; a four-letter {@code SUPP} names no parent; and the token column
 * answers every channel, its first replaced row included, wherever {@code IDVAR} / {@code IDVARVAL}
 * stand.
 */
class ChildEntriesReachTest
{

    private static MatchDataset child(String name, String... keys)
    {
        MatchDataset md = new MatchDataset();
        md.setName(name);
        md.setChild(Boolean.TRUE);
        md.setKeys(List.of(keys));
        return md;
    }


    private static IDataTable pointer(String name)
    {
        return RealTables.of(name).str("RDOMAIN", "AE").str("STUDYID", "S1").str("USUBJID", "01")
                .str("IDVAR", "AESEQ").str("IDVARVAL", "1").build();
    }


    @Test
    void theEntryNamingThePrimaryWinsOverTheFirst()
    {
        MatchDataset first = child("XX", "USUBJID", "IDVAR", "IDVARVAL");
        List<String> own = List.of("STUDYID", "USUBJID");
        for (String name : List.of("SUPPAE", "SUPP--"))
        {
            MatchDataset naming = child(name, "STUDYID", "USUBJID", "IDVAR", "IDVARVAL");
            ChildMergeSpec spec = ChildEntries.spec(List.of(first, naming), pointer("SUPPAE"));
            assertEquals(own, java.util.Objects.requireNonNull(spec, name).getSubjectKeys(), name);
        }
        ChildMergeSpec none = ChildEntries.spec(
                List.of(first, child("SUPPCM", "STUDYID", "USUBJID", "IDVAR", "IDVARVAL")),
                pointer("SUPPAE"));
        assertEquals(List.of("USUBJID"), java.util.Objects.requireNonNull(none).getSubjectKeys(),
                "no entry names the primary: the first Child entry");
    }


    @Test
    void aFourLetterSuppNamesNoParent()
    {
        IDataTable bare = RealTables.of("SUPP").str("USUBJID", "01").str("IDVAR", "AESEQ")
                .str("IDVARVAL", "1").build();
        assertNull(ChildEntries.spec(List.of(child("SUPP", "USUBJID", "IDVAR", "IDVARVAL")), bare));
        IDataTable suppae = RealTables.of("SUPPAE").str("USUBJID", "01").str("IDVAR", "AESEQ")
                .str("IDVARVAL", "1").build();
        assertNotNull(
                ChildEntries.spec(List.of(child("SUPPAE", "USUBJID", "IDVAR", "IDVARVAL")), suppae),
                "the control: SUPPAE implies AE");
    }


    /**
     * {@code IDVAR} and {@code IDVARVAL} at the table's first positions still drive the token view,
     * and the token column answers its row count and its raw values — the first replaced row the
     * token, an unreplaced row the stored text.
     */
    @Test
    void thePointerColumnsAtTheFirstPositionsStillReadTheTokens()
    {
        IDataTable parent = RealTables.of("AE").str("USUBJID", "01").lng("AESEQ", 1L).build();
        IDataTable[] shapes =
        {
                RealTables.of("CO").str("IDVAR", "AESEQ", "AESEQ", "AESEQ")
                        .str("IDVARVAL", "1.0", "1", "2.0").str("RDOMAIN", "AE", "AE", "AE")
                        .str("USUBJID", "01", "01", "01").build(),
                RealTables.of("CO").str("IDVARVAL", "1.0", "1", "2.0")
                        .str("IDVAR", "AESEQ", "AESEQ", "AESEQ").str("RDOMAIN", "AE", "AE", "AE")
                        .str("USUBJID", "01", "01", "01").build()
        };
        for (IDataTable co : shapes)
        {
            ChildMergeSpec spec = java.util.Objects.requireNonNull(
                    ChildEntries.spec(List.of(child("CO", "USUBJID", "IDVAR", "IDVARVAL")), co));
            IDataTable tokens = ChildEntries.withPointerTokens(co, spec,
                    name -> "AE".equalsIgnoreCase(name) ? parent : null);
            int col = tokens.getMetaData().getColumnIndex("IDVARVAL");
            net.cumba.datatable.IDataTableColumn column = tokens.getColumn(col);
            assertEquals(3L, column.getRowCount());
            assertEquals("1", column.getValue(0), "the first replaced row");
            assertEquals("1", column.getValue(1), "a conformant row keeps its own text");
            assertEquals("2", column.getValue(2));
            assertEquals(DataValueType.STRING, tokens.getMetaData().getColumn(col).getType());
        }
    }


    /**
     * CJ-2 W7 (BOUND): the parent's pointer column decides the token kind wherever it stands — at
     * the parent's first position too, a numeric {@code AESEQ} reads {@code "1.0"} as {@code "1"}.
     */
    @Test
    void aParentPointerColumnAtItsFirstPositionStillDecidesTheTokenKind()
    {
        IDataTable parent = RealTables.of("AE").lng("AESEQ", 1L).str("USUBJID", "01").build();
        IDataTable co = RealTables.of("CO").str("USUBJID", "01").str("IDVAR", "AESEQ")
                .str("IDVARVAL", "1.0").str("RDOMAIN", "AE").build();
        ChildMergeSpec spec = java.util.Objects.requireNonNull(
                ChildEntries.spec(List.of(child("CO", "USUBJID", "IDVAR", "IDVARVAL")), co));
        IDataTable tokens = ChildEntries.withPointerTokens(co, spec,
                name -> "AE".equalsIgnoreCase(name) ? parent : null);
        int col = tokens.getMetaData().getColumnIndex("IDVARVAL");
        assertEquals("1", tokens.getColumn(col).getValue(0));
    }


    /**
     * CJ-2 W7 (MATH): the replaced rows grow past their first allocation — the ninth replaced row
     * and every one after it still read their token.
     */
    @Test
    void everyReplacedRowPastTheFirstEightReadsItsToken()
    {
        int n = 20;
        IDataTable parent = RealTables.of("AE").str("USUBJID", "01").lng("AESEQ", 1L).build();
        String[] subject = new String[n];
        String[] idvar = new String[n];
        String[] value = new String[n];
        String[] domain = new String[n];
        for (int i = 0; i < n; i++)
        {
            subject[i] = "01";
            idvar[i] = "AESEQ";
            value[i] = (i + 1) + ".0";
            domain[i] = "AE";
        }
        IDataTable co = RealTables.of("CO").str("USUBJID", subject).str("IDVAR", idvar)
                .str("IDVARVAL", value).str("RDOMAIN", domain).build();
        ChildMergeSpec spec = java.util.Objects.requireNonNull(
                ChildEntries.spec(List.of(child("CO", "USUBJID", "IDVAR", "IDVARVAL")), co));
        IDataTable tokens = ChildEntries.withPointerTokens(co, spec,
                name -> "AE".equalsIgnoreCase(name) ? parent : null);
        net.cumba.datatable.IDataTableColumn column = tokens
                .getColumn(tokens.getMetaData().getColumnIndex("IDVARVAL"));
        for (int i = 0; i < n; i++)
        {
            assertEquals(String.valueOf(i + 1), column.getValue(i), "row " + i);
        }
    }
}
