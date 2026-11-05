package net.cumba.corej.core.metadata;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.IDataTableRow;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * A data set that carries its <b>declared</b> CDISC domain
 * ({@code PLAN-corej-engine-cdash-metadata} P5, E-7, CE-Q3 (a), CE-D14 (ii)): the loaded table,
 * unchanged, whose metadata holds one more custom entry,
 * {@link CdiscDomainResolver#DECLARED_DOMAIN_KEY}. The run sets it once, when it loads a data set
 * its dataset → domain alias map names ({@code StudyValidationParams#datasetDomainAliases}, the
 * CLI's {@code --dataset-domain NAME=DOMAIN}); every domain reader then reads it through
 * {@link CdiscDomainResolver#declaredDomainOf} below the row-0 {@code DOMAIN} cell and the Define's
 * declaration — the data set carries its own identity, so no reader needs the run's resolver, and
 * nothing reads a static or a thread-local (memory <i>prefer per-component over central</i>).
 *
 * <p>
 * Every read is forwarded to the loaded table: its rows, columns, cells, {@linkplain #reader
 * readers} (their kind stays the base's — the values are the base's) and content status. Only
 * {@link #getMetaData()} differs, rebuilt when the base hands out a different metadata instance. ⚠
 * The engine reads no display formats, so the format reads of the internal {@code IDataTable}
 * (absent from its OSS twin, whose source this file shares) keep their defaults here.
 * </p>
 *
 * <p>
 * Thread-safe when the base is (the one cached metadata is published through a volatile field and
 * is immutable).
 * </p>
 */
public final class DeclaredDomainTable implements IDataTable
{

    private final IDataTable base;

    private final String domain;

    /** The base's metadata and its declared copy, rebuilt when the base's instance changes. */
    private volatile @Nullable Snapshot snapshot;

    private record Snapshot(DataTableMeta source, DataTableMeta declared)
    {
    }

    private DeclaredDomainTable(IDataTable aBase, String aDomain)
    {
        base = aBase;
        domain = aDomain;
    }


    /**
     * {@code aTable} declaring {@code aDomain} (stripped, upper-cased). A table that already
     * declares a domain this way is re-declared from its base, never wrapped twice.
     *
     * @param aTable
     *            the loaded data set
     * @param aDomain
     *            the CDISC domain it declares (not blank)
     * @return the declaring table
     * @throws IllegalArgumentException
     *             when {@code aDomain} is blank
     */
    public static DeclaredDomainTable declare(IDataTable aTable, String aDomain)
    {
        Objects.requireNonNull(aTable, "aTable");
        if (aDomain == null || aDomain.isBlank())
        {
            throw new IllegalArgumentException("a declared domain must not be blank");
        }
        IDataTable base = aTable instanceof DeclaredDomainTable declared ? declared.base : aTable;
        return new DeclaredDomainTable(base, aDomain.strip().toUpperCase(Locale.ROOT));
    }


    /** The loaded data set this one declares a domain for. */
    public IDataTable base()
    {
        return base;
    }


    /** The declared domain, upper-cased. */
    public String declaredDomain()
    {
        return domain;
    }


    @Override
    public DataTableMeta getMetaData()
    {
        DataTableMeta source = base.getMetaData();
        Snapshot s = snapshot;
        if (s == null || s.source() != source)
        {
            s = new Snapshot(source, DataTableMeta.builderFrom(source)
                    .addMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY, domain).build());
            snapshot = s;
        }
        return s.declared();
    }


    @Override
    public long getRowCount()
    {
        return base.getRowCount();
    }


    @Override
    public int getColumnCount()
    {
        return base.getColumnCount();
    }


    @Override
    public int getColumnIndex(String aColumnName)
    {
        return base.getColumnIndex(aColumnName);
    }


    @Override
    public String getRowName(long aRowIndex)
    {
        return base.getRowName(aRowIndex);
    }


    @Override
    public long getRealRowIndex(long aRowIndex)
    {
        return base.getRealRowIndex(aRowIndex);
    }


    @Override
    public long getDisplayRowIndex(long aRealRowIndex)
    {
        return base.getDisplayRowIndex(aRealRowIndex);
    }


    @Override
    public IDataTableRow getRow(long aRow)
    {
        return base.getRow(aRow);
    }


    @Override
    public Stream<IDataTableRow> getRows()
    {
        return base.getRows();
    }


    @Override
    public Stream<IDataTableRow> getRows(long aStartRowIndex, long aEndRowIndex)
    {
        return base.getRows(aStartRowIndex, aEndRowIndex);
    }


    @Override
    public IDataTableColumn getColumn(int aColumn)
    {
        return base.getColumn(aColumn);
    }


    @Override
    public IDataTableColumn getColumn(String aColumnName)
    {
        return base.getColumn(aColumnName);
    }


    @Override
    public Stream<IDataTableColumn> getColumns()
    {
        return base.getColumns();
    }


    @Override
    public Stream<IDataTableColumn> getColumns(String... aColumnNames)
    {
        return base.getColumns(aColumnNames);
    }


    @Override
    public Stream<IDataTableColumn> getColumns(Collection<String> aColumnNames)
    {
        return base.getColumns(aColumnNames);
    }


    @Override
    public Stream<IDataTableColumn> getColumns(int... aColumnIndices)
    {
        return base.getColumns(aColumnIndices);
    }


    @Override
    public @Nullable Object getValue(long aRow, int aColumn)
    {
        return base.getValue(aRow, aColumn);
    }


    @Override
    public @Nullable Object getValue(long aRow, String aColumn)
    {
        return base.getValue(aRow, aColumn);
    }


    @Override
    public IDataValue getDataValue(long aRow, int aColumn)
    {
        return base.getDataValue(aRow, aColumn);
    }


    @Override
    public IDataValue getDataValue(long aRow, String aColumn)
    {
        return base.getDataValue(aRow, aColumn);
    }


    @Override
    public boolean isMissingOrNull(long aRow, int aColumn)
    {
        return base.isMissingOrNull(aRow, aColumn);
    }


    @Override
    public boolean isEmptyOrMissing(long aRow, int aColumn)
    {
        return base.isEmptyOrMissing(aRow, aColumn);
    }


    @Override
    public boolean isSupplied(long aRow, int aColumn)
    {
        return base.isSupplied(aRow, aColumn);
    }


    @Override
    public IColumnReader reader(int aColumn)
    {
        return base.reader(aColumn);
    }


    @Override
    public int hashCodeAt(long aRow, int aColumn)
    {
        return base.hashCodeAt(aRow, aColumn);
    }


    @Override
    public ColumnContent getColumnContent(int aColumn)
    {
        return base.getColumnContent(aColumn);
    }


    @Override
    public ColumnContent[] getColumnContents()
    {
        return base.getColumnContents();
    }


    @Override
    public long contentGeneration()
    {
        return base.contentGeneration();
    }


    @Override
    public String toString()
    {
        return base + " (declared domain " + domain + ")";
    }
}
