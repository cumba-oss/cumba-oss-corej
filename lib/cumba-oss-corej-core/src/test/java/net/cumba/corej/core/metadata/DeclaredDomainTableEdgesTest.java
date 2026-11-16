package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.exec.CdashPlacement;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.IDataTableRow;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Edges of {@link DeclaredDomainTable} the base test leaves open: each forwarded read hands back
 * the base's own answer (checked against a base whose every read answers something no default
 * would), the scenario declaration (DS-D5), and the description.
 */
class DeclaredDomainTableEdgesTest
{

    private static IDataTable mock()
    {
        return MockTable.of().name("AE_EXPORT").col("STUDYID", "S1", "S1")
                .col("AETERM", "HEADACHE", "NAUSEA").build();
    }

    /**
     * A base whose every read answers a fixed, distinctive value (never a default's answer), so a
     * wrapper that answers anything but the base's value is seen.
     */
    private static final class DistinctBase implements IDataTable
    {

        private final IDataTable mock = mock();

        private final IDataTableRow row = mock.getRow(1);

        private final IDataTableColumn column = mock.getColumn(1);

        private final IColumnReader reader = mock.reader(1);

        private final IDataValue value = mock.getDataValue(1, 1);

        private final ColumnContent content = new ColumnContent(ColumnContent.Fill.EMPTY,
                ColumnContent.Uniformity.MULTI_VALUES);

        @Override
        public DataTableMeta getMetaData()
        {
            return mock.getMetaData();
        }


        @Override
        public long getRowCount()
        {
            return 2;
        }


        @Override
        public @Nullable Object getValue(long aRow, int aColumn)
        {
            return "cell " + aRow + "/" + aColumn;
        }


        @Override
        public @Nullable Object getValue(long aRow, String aColumn)
        {
            return "cell " + aRow + "/" + aColumn;
        }


        @Override
        public int getColumnCount()
        {
            return 7;
        }


        @Override
        public int getColumnIndex(String aColumnName)
        {
            return 5;
        }


        @Override
        public String getRowName(long aRowIndex)
        {
            return "row-" + aRowIndex;
        }


        @Override
        public long getRealRowIndex(long aRowIndex)
        {
            return aRowIndex + 40;
        }


        @Override
        public long getDisplayRowIndex(long aRealRowIndex)
        {
            return aRealRowIndex + 30;
        }


        @Override
        public IDataTableRow getRow(long aRow)
        {
            return row;
        }


        @Override
        public Stream<IDataTableRow> getRows()
        {
            return Stream.of(row);
        }


        @Override
        public Stream<IDataTableRow> getRows(long aStartRowIndex, long aEndRowIndex)
        {
            return Stream.of(row, row);
        }


        @Override
        public IDataTableColumn getColumn(int aColumn)
        {
            return column;
        }


        @Override
        public IDataTableColumn getColumn(String aColumnName)
        {
            return column;
        }


        @Override
        public Stream<IDataTableColumn> getColumns()
        {
            return Stream.of(column);
        }


        @Override
        public Stream<IDataTableColumn> getColumns(String... aColumnNames)
        {
            return Stream.of(column);
        }


        @Override
        public Stream<IDataTableColumn> getColumns(Collection<String> aColumnNames)
        {
            return Stream.of(column);
        }


        @Override
        public Stream<IDataTableColumn> getColumns(int... aColumnIndices)
        {
            return Stream.of(column);
        }


        @Override
        public IDataValue getDataValue(long aRow, int aColumn)
        {
            return value;
        }


        @Override
        public IDataValue getDataValue(long aRow, String aColumn)
        {
            return value;
        }


        @Override
        public boolean isMissingOrNull(long aRow, int aColumn)
        {
            return aColumn == 1;
        }


        @Override
        public boolean isEmptyOrMissing(long aRow, int aColumn)
        {
            return aColumn == 1;
        }


        @Override
        public boolean isSupplied(long aRow, int aColumn)
        {
            return aColumn == 1;
        }


        @Override
        public IColumnReader reader(int aColumn)
        {
            return reader;
        }


        @Override
        public int hashCodeAt(long aRow, int aColumn)
        {
            return 4711;
        }


        @Override
        public ColumnContent getColumnContent(int aColumn)
        {
            return content;
        }


        @Override
        public ColumnContent[] getColumnContents()
        {
            return new ColumnContent[]
            {
                    content, content
            };
        }


        @Override
        public long contentGeneration()
        {
            return 17;
        }


        @Override
        public String toString()
        {
            return "BASE";
        }
    }

    /** Every read the wrapper forwards answers exactly what the base answers. */
    @Test
    void everyForwardedReadAnswersTheBasesValue()
    {
        DistinctBase base = new DistinctBase();
        DeclaredDomainTable t = DeclaredDomainTable.declare(base, "AE");

        assertEquals(2, t.getRowCount());
        assertEquals(7, t.getColumnCount());
        assertEquals(5, t.getColumnIndex("AETERM"));
        assertEquals("row-1", t.getRowName(1));
        assertEquals(41, t.getRealRowIndex(1));
        assertEquals(31, t.getDisplayRowIndex(1));
        assertSame(base.row, t.getRow(1));
        assertEquals(List.of(base.row), t.getRows().toList());
        assertEquals(List.of(base.row, base.row), t.getRows(0, 2).toList());
        assertSame(base.column, t.getColumn(1));
        assertSame(base.column, t.getColumn("AETERM"));
        assertEquals(List.of(base.column), t.getColumns().toList());
        assertEquals(List.of(base.column), t.getColumns("AETERM").toList());
        assertEquals(List.of(base.column), t.getColumns(List.of("AETERM")).toList());
        assertEquals(List.of(base.column), t.getColumns(1).toList());
        assertEquals("cell 1/0", t.getValue(1, 0));
        assertEquals("cell 1/AETERM", t.getValue(1, "AETERM"));
        assertSame(base.value, t.getDataValue(1, 1));
        assertSame(base.value, t.getDataValue(1, "AETERM"));
        assertTrue(t.isMissingOrNull(0, 1));
        assertFalse(t.isMissingOrNull(0, 0));
        assertTrue(t.isEmptyOrMissing(0, 1));
        assertFalse(t.isEmptyOrMissing(0, 0));
        assertTrue(t.isSupplied(0, 1));
        assertFalse(t.isSupplied(0, 0));
        assertSame(base.reader, t.reader(1));
        assertEquals(4711, t.hashCodeAt(0, 0));
        assertSame(base.content, t.getColumnContent(0));
        assertArrayEquals(new ColumnContent[]
        {
                base.content, base.content
        }, t.getColumnContents());
        assertEquals(17, t.contentGeneration());
    }


    /**
     * DS-D5: a declared scenario lands in the metadata under its key (stripped, case kept), a table
     * declaring only a domain carries no scenario entry, and a scenario-only table carries no
     * domain entry.
     */
    @Test
    void aDeclaredScenarioIsCarriedAndOnlyWhenDeclared()
    {
        DeclaredDomainTable scenarioOnly = DeclaredDomainTable.declareScenario(mock(),
                " Visit Scenario ");
        assertEquals("Visit Scenario", scenarioOnly.declaredScenario());
        assertNull(scenarioOnly.declaredDomain());
        assertEquals("Visit Scenario",
                scenarioOnly.getMetaData().getMetaData(CdashPlacement.DECLARED_SCENARIO_KEY));
        assertNull(scenarioOnly.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY));

        DeclaredDomainTable domainOnly = DeclaredDomainTable.declare(mock(), "ae");
        assertNull(domainOnly.declaredScenario());
        assertNull(domainOnly.getMetaData().getMetaData(CdashPlacement.DECLARED_SCENARIO_KEY));
        assertFalse(
                domainOnly.getMetaData().getMetaDataKeys()
                        .contains(CdashPlacement.DECLARED_SCENARIO_KEY),
                "no scenario entry at all, not even a null one");
    }


    /** Declaring a scenario on a domain-declaring table keeps the domain and wraps once. */
    @Test
    void aScenarioOnADeclaredTableKeepsItsDomainAndWrapsOnce()
    {
        IDataTable base = mock();
        DeclaredDomainTable both = DeclaredDomainTable
                .declareScenario(DeclaredDomainTable.declare(base, "cm"), "S1");
        assertSame(base, both.base());
        assertEquals("CM", both.declaredDomain());
        assertEquals("S1", both.declaredScenario());
        assertEquals("CM", both.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY));
        assertEquals("S1", both.getMetaData().getMetaData(CdashPlacement.DECLARED_SCENARIO_KEY));

        DeclaredDomainTable redeclared = DeclaredDomainTable.declare(both, "ae");
        assertEquals("S1", redeclared.declaredScenario(),
                "a re-declared domain keeps the scenario");
        assertSame(base, redeclared.base());
    }


    /** A blank scenario is refused. */
    @Test
    void aBlankScenarioIsRefused()
    {
        assertThrows(IllegalArgumentException.class,
                () -> DeclaredDomainTable.declareScenario(mock(), " "));
    }


    /** The description names the base and each declaration that is present, only those. */
    @Test
    void theDescriptionNamesThePresentDeclarations()
    {
        DistinctBase base = new DistinctBase();
        assertEquals("BASE (declared domain AE)",
                DeclaredDomainTable.declare(base, "AE").toString());
        assertEquals("BASE (declared scenario S1)",
                DeclaredDomainTable.declareScenario(base, "S1").toString());
        assertEquals("BASE (declared domain AE) (declared scenario S1)", DeclaredDomainTable
                .declareScenario(DeclaredDomainTable.declare(base, "AE"), "S1").toString());
    }
}
