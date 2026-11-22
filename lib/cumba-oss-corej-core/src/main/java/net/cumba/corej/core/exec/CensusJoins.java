package net.cumba.corej.core.exec;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.MergeRequest;
import net.cumba.datatable.merge.MergedTable;
import net.cumba.datatable.merge.MergedTables;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The joined datasets the static fold census stands for ({@code FoldCapability.censusContext},
 * engine gap EG-CG-W5R-2): one presence-only part per qualifier whose columns the rule's
 * {@code Requirements.Variables} gate guarantees present, carrying exactly those columns.
 *
 * <p>
 * Why. The census evaluates a Check with every column it reads absent except the gated ones. A
 * gated qualified column ({@code Variables.All: DS.DSUSCHFL:C}) is present in every dataset the
 * rule runs on, exactly as a gated bare column is, and {@code FoldCapability.mayAbsentFold} /
 * {@code refusals} count it so ({@code guaranteedPresent}). The level calculus, however, answers a
 * qualified name from the join map alone ({@code BroadcastFold.bindColumnLevel}): with no join on
 * the census context, {@code DS.DSUSCHFL} read absent, so the census called a rule absent-fold
 * capable whose {@code Message_Folded} key the loader refuses — the contradiction the corpus lint
 * {@code MessageFoldedCoverageLintTest} reported on {@code COREJ-SEND-0962}. A part per qualifier
 * makes the census's presence the gate's presence, and nothing more.
 * </p>
 *
 * <p>
 * What a part answers: a gated column is present ({@link JoinLookup#lacksColumnOnEveryRow} false,
 * {@link JoinLookup#hasColumn} true), every other column of that dataset absent — read as the
 * merged view reads an absent partner column ({@link JoinLookup#absentJoinedColumnValue}, the
 * rule-expected default), so an ungated column of a gated dataset folds exactly as one of a dataset
 * with no part does. Its type is unknown ({@link JoinLookup#declaredTypeOf}'s default
 * {@code MISSING}: never gated). ⛔ The census never reads a VALUE of a present column — a leaf
 * reading one is undecided there — so such a read, its column metadata, the column list and the
 * {@code _matched_} flag fail loudly instead of inventing data.
 * </p>
 */
public final class CensusJoins
{

    private CensusJoins()
    {
    }


    /**
     * A merged view over {@code table}'s own rows whose only joins are the presence parts of
     * {@code present} — qualifier → the columns that part carries — or {@code null} when there is
     * no qualifier (the census then runs with no merged view, as before). Qualifiers and column
     * names match ignoring letter case, as the gate's own comparison does
     * ({@code FoldCapability.guaranteedPresent}); the view serves no SUPP qualifier and is never a
     * dataset's shared one.
     *
     * @param table
     *            the census table (the view's evaluation table)
     * @param present
     *            per qualifier, the columns its part carries
     * @return the view, or {@code null} when {@code present} is empty
     */
    public static MergedEvaluation.@Nullable Built view(IDataTable table,
            Map<String, ? extends Collection<String>> present)
    {
        if (present.isEmpty())
        {
            return null;
        }
        Map<String, JoinLookup> lookups = new LinkedHashMap<>();
        present.forEach((qualifier, columns) -> lookups.put(qualifier,
                new PresenceLookup(qualifier, columns)));
        MergedTable alone = MergedTables
                .build(MergeRequest.builder().primary(table).resolver(_ -> null).build());
        return new MergedEvaluation.Built(alone, table, lookups, List.of(), Set.of(), Map.of(),
                false, false, false, false);
    }

    /** One presence-only part: its gated columns present, every other column absent. */
    static final class PresenceLookup implements JoinLookup
    {

        private final String qualifier;

        private final Set<String> columns;

        PresenceLookup(String aQualifier, Collection<String> aColumns)
        {
            qualifier = aQualifier;
            TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            names.addAll(aColumns);
            columns = Collections.unmodifiableSet(names);
        }


        /**
         * {@inheritDoc} An absent column answers the rule-expected default, as the merged view
         * answers it; a present (gated) column is never read by the census and fails loudly.
         */
        @Override
        public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                boolean numericExpected)
        {
            if (columns.contains(columnName))
            {
                throw new UnsupportedOperationException("the fold census reads no value of the"
                        + " gated column " + qualifier + "." + columnName);
            }
            return JoinLookup.absentJoinedColumnValue(numericExpected);
        }


        @Override
        public boolean hasColumn(IDataTable primaryTable, long row, String columnName)
        {
            return columnName != null && columns.contains(columnName);
        }


        @Override
        public boolean lacksColumnOnEveryRow(String columnName)
        {
            return !columns.contains(columnName);
        }


        /**
         * {@inheritDoc} {@code null} for an absent column; a present (gated) column has no metadata
         * the census could honestly give, so its read fails loudly.
         */
        @Override
        public @Nullable DataTableColumnMeta columnMeta(String columnName)
        {
            if (columns.contains(columnName))
            {
                throw new UnsupportedOperationException("the fold census carries no metadata of"
                        + " the gated column " + qualifier + "." + columnName);
            }
            return null;
        }


        @Override
        public String getDatasetName()
        {
            return qualifier;
        }
    }
}
