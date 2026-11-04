package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * Wildcard-operand value collection for the native engine.
 *
 * <p>
 * <strong>The class name is historical.</strong> General value-position resolution moved into
 * {@code ExprCompiler} when the legacy per-row operator engine was removed; what remains here is
 * the per-row wildcard column enumeration that the compiled plan still delegates, because it has to
 * enumerate matching columns against the row's driver values. A rename is deliberately deferred.
 * </p>
 */
public final class ValueResolver
{

    private ValueResolver()
    {
    }


    /**
     * Fix #37 / Epic B1 — entry point for the native evaluator's {@code ${*}} wildcard membership
     * plan. Resolves a {@link OperandSubstitutor.Wildcard} operand at the given row to the list of
     * foreign / local column values whose names match the (driver-substituted) anchored pattern.
     *
     * @param wild
     *            the parsed wildcard operand
     * @param cachedPattern
     *            a pre-compiled column-name {@link java.util.regex.Pattern} (driver-free
     *            wildcards), or {@code null} to compile it from the row's drivers
     * @param ctx
     *            the evaluation context
     * @param row
     *            the 0-based row index
     * @return the matched column values for the row (never {@code null}); a {@code String} for a
     *         present character value, the {@link IDataValue} cell for a present numeric one (its
     *         exact value, D84 — {@code PLAN-in-cell-member-exact-value}), a {@link MissingValue}
     *         for a missing one — the identity, never a rendering, so {@code Primitives.MemberSet}
     *         can classify it
     */
    public static List<Object> resolveWildcardValues(OperandSubstitutor.Wildcard wild,
            java.util.regex.@Nullable Pattern cachedPattern, EvaluationContext ctx, long row)
    {
        java.util.regex.Pattern pattern = cachedPattern != null ? cachedPattern
                : OperandSubstitutor.toColumnPattern(wild, ctx, row);
        return collectWildcardValues(wild, pattern, ctx, row);
    }


    /** The joined dataset's column names matching {@code pattern} (see the call site). */
    private static List<String> matchingColumnNames(JoinLookup lookup,
            java.util.regex.Pattern pattern)
    {
        List<String> out = new ArrayList<>();
        for (net.cumba.datatable.DataTableColumnMeta column : lookup.columns())
        {
            if (pattern.matcher(column.getName()).matches())
            {
                out.add(column.getName());
            }
        }
        return out;
    }


    private static List<Object> collectWildcardValues(OperandSubstitutor.Wildcard wild,
            java.util.regex.Pattern pattern, EvaluationContext ctx, long row)
    {
        // Foreign-dataset wildcard — enumerate columns of the foreign dataset and pull values
        // through its part of the merged view at the evaluation row.
        if (wild.foreignDataset() != null)
        {
            String foreign = wild.foreignDataset();
            JoinLookup lookup = ctx.joins().get(foreign);
            if (lookup == null)
            {
                // ⚠ Engine prose another repository may match: the sibling rules repository's
                // NativeCorpusFullCoverageTest allow-lists a structural thrower by rule id plus a
                // String.contains on its message (KNOWN_UNDISPATCHABLE — empty since 2026-09-25;
                // CDISC-AD0720 was its last entry). EngineErrorMessageContractTest pins the
                // fragment; reword both, and any entry that names it, in one wave. (Reworded in
                // W6 of PLAN-merged-evaluation-table: the joins are the merged view's parts, not
                // an interface the caller provides.)
                throw new OperandSubstitutor.SubstitutionException("wildcard operand needs a"
                        + " Match_Datasets part for foreign dataset `" + foreign
                        + "`, but the rule's merged view has none (Match_Datasets missing?)");
            }
            // W3d of PLAN-merged-evaluation-table (MQ6): the joined dataset's REAL columns as the
            // merged schema lists them — the lookup's own column set (every lookup enumerates:
            // T2 L4 retired the inventory fallback a row-dependent RELREC lookup needed until W5)
            List<String> columnNames = matchingColumnNames(lookup, pattern);
            List<Object> result = new ArrayList<>(columnNames.size());
            for (String colName : columnNames)
            {
                // JOINED arm — the TYPED channel (PLAN-joined-value-accessor §2a; owner 2026-09-21:
                // "I rule it's the same kind, so it's empty string or MIS as well"). This used to
                // read the RAW lookup and drop a null, which was never a semantic — only an
                // accident
                // of a @Nullable accessor. lookupValue answers the column's TYPE DEFAULT for an
                // unmatched row (D72/D72a-1), which IS the ruling.
                //
                // numericExpected=false decides the ABSENT-COLUMN arm only, and the column cannot
                // be
                // absent here: every colName comes from this very foreign dataset's metadata.
                // Passing
                // the rule's expectation would be unreachable-by-construction dressed as config.
                // ⭐⭐ §2a — an UNMATCHED row contributes the column's TYPE DEFAULT ("" for a
                // character column, a MissingValue for a numeric one), owner 2026-09-21: "I rule
                // it's
                // the same kind, so it's empty string or MIS as well."
                //
                // ⛔⛔ A MATCHED row whose cell is a genuine MissingValue keeps being DROPPED, and
                // that
                // distinction is the whole reason matchedRow() is consulted here. Getting this
                // wrong
                // is what the terminal review caught (HIGH-1): the raw read this method used to do
                // ended in ScalarSemantics.resolvedString, which answers null for a missing cell,
                // so
                // BOTH cases were dropped. §2a ruled only the unmatched one. Contributing a matched
                // missing as well would make a finding disappear for a subject that DOES match its
                // ADSL row but whose TRT02P is blank — a shape no ruling covers. And it is the
                // local
                // arm's own 2026-09-18 ruling read across: a blank cell "contributes nothing".
                //
                // ⚠ The two cases are indistinguishable from the VALUE alone on a numeric column —
                // unmatched yields MIS and a matched missing may also be MIS — which is precisely
                // why
                // this asks the join, not the value. The production JoinLookup answers
                // matchedRow (MergedViewLookup: the part's supplied marker).
                IDataValue dv = lookup.lookupValue(ctx.getTable(), row, colName, false);
                MissingValue identity = TypedValue.missingIdentityOf(dv);
                if (identity != null && lookup.matchedRow(ctx.getTable(), row))
                {
                    continue; // matched, but the cell is missing -> contributes nothing
                }
                // The member's IDENTITY, never its rendering: MissingValue.toString() renders its
                // display string, so adding the rendering would let a PRESENT text cell holding "."
                // match a missing member — the JKM R5 collision class (Primitives.MemberSet).
                //
                // ⚠ TypedValue.missingIdentityOf, not `getValue() instanceof MissingValue`: the
                // canonical spelling has a SECOND arm for a NaN-carrying DataValueDouble, whose
                // getValue() is a Double and whose getValueAsString() is "NaN". The weaker
                // predicate
                // would have put that rendering into the member set — the very collision two lines
                // up
                // (terminal review, MED-2).
                result.add(identity != null ? identity : memberOf(dv));
            }
            return result;
        }
        // Local-table wildcard. Same pattern: cache by (table, Pattern).
        // The LOCAL arm drops a missing cell because that is its OWN owner ruling (2026-09-18,
        // quoted below): a blank char cell is MissingValue.MIS and "contributes nothing, exactly
        // like a blank numeric cell"; a genuinely stored "" contributes "".
        // ⭐ CORRECTED (PLAN-qualified-name-uniformity-review N32): this comment used to say the two
        // arms "still disagree on a MATCHED-but-blank cell: the joined arm contributes its value,
        // the local arm drops it". Stale since the joined arm's terminal-review fix (HIGH-1): on
        // every MATCHED row the arms agree — a missing cell is dropped by both, a stored ""
        // contributes on both. They differ only on an UNMATCHED join row, which has no local
        // counterpart (a local column is never "unmatched"; §2a rules it the type default).
        net.cumba.datatable.IDataTable localTable = ctx.getTable();
        int[] matchingColIdx = ctx.getWildcardColumns().matchingColumns(localTable, pattern);
        List<Object> result = new ArrayList<>(matchingColIdx.length);
        for (int c : matchingColIdx)
        {
            // A blank resolves per ScalarSemantics.resolvedString, which is type-INDEPENDENT.
            // ⭐ CORRECTED (owner ruling, 2026-09-18): this comment used to say a blank character
            // cell "still contributes '' … whether the file wrote an empty string or an explicit
            // null". The explicit-null half is now false — a null char cell is MissingValue.MIS
            // (the datatable repository's d4edd59) and contributes nothing, exactly like a blank
            // numeric cell. A genuinely STORED "" is still a present value and still contributes
            // "".
            // PLAN-in-cell-member-exact-value: ScalarSemantics.resolvedString's reads, in its
            // order — the raw String first (the character fast path, no cell allocated), a missing
            // cell dropped — except that a present NUMERIC cell is handed over as the cell.
            net.cumba.datatable.IDataTableColumn column = localTable.getColumn(c);
            if (column.getValue(row) instanceof String s)
            {
                result.add(s);
                continue;
            }
            IDataValue dv = column.getDataValue(row);
            if (!dv.isMissingOrInvalid())
            {
                result.add(memberOf(dv));
            }
        }
        return result;
    }


    /**
     * A present cell as a wildcard member ({@code PLAN-in-cell-member-exact-value} CM-6): a numeric
     * cell ({@code DOUBLE} / {@code LONG}) as the cell itself, so {@code Primitives.MemberSet}
     * keeps its exact value (D84: {@code ==} compares a cell's double, never its rendering) beside
     * its text; any other cell as its text.
     */
    private static Object memberOf(IDataValue dv)
    {
        net.cumba.datatable.values.DataValueType type = dv.getType();
        return type == net.cumba.datatable.values.DataValueType.DOUBLE
                || type == net.cumba.datatable.values.DataValueType.LONG ? dv
                        : dv.getValueAsString();
    }

}
