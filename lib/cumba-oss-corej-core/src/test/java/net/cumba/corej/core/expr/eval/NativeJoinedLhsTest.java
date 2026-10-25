package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.Map;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.exec.TextJoinLookups;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.ast.Expr.BinOp;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Verifies the R9-2 resolution: an <b>unqualified</b> name that is absent from the primary table
 * but present in a {@code Match_Datasets} join resolves via the same scalar
 * {@link JoinLookup#lookupValue} the <b>qualified</b> {@code DS.COL} form uses — so qualified and
 * unqualified foreign references are treated identically. A genuinely-missing name (in neither the
 * primary table nor any join) still yields an empty {@link BitSet} (the missing-column contract).
 */
@ExtendWith(MockitoExtension.class)
class NativeJoinedLhsTest
{

    private static Expr ref(String n, OperandKind kind)
    {
        return new Expr.Ref(n, kind);
    }


    private static BitSet bits(int... rows)
    {
        BitSet bs = new BitSet();
        for (int r : rows)
        {
            bs.set(r);
        }
        return bs;
    }


    @Test
    void unqualifiedForeignLhsNoLongerMatchesQualified()
    {
        IDataTable primary = MockTable.of().col("AVAL", "1", "2", "3").build();
        IDataTable dm = MockTable.of().name("DM").col("DMVAL", "1", "X", "3").build();
        DatasetResolver resolver = ds -> "DM".equals(ds) ? dm : null;

        // Row-aligned join lookup (test simplification): primary row i ↔ DM row i.
        JoinLookup lookup = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                int idx = dm.getMetaData().getColumnIndex(columnName);
                return TextJoinLookups.cell(
                        idx < 0 ? null : dm.getColumn(idx).getDataValue(row).getValueAsString());
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }
        };

        EvaluationContext ctx = EvaluationContext.builder().table(primary).datasetResolver(resolver)
                .mergedView(ExecCalls.joinsView(Map.of("DM", lookup))).build();

        // Unqualified foreign LHS: DMVAL == AVAL → [1,X,3] vs [1,2,3] → rows 0,2 equal.
        Expr unqualified = new Expr.Binary(BinOp.EQ, ref("DMVAL", OperandKind.COLUMN),
                ref("AVAL", OperandKind.COLUMN));
        // Qualified foreign LHS: DM.DMVAL == AVAL → must give the identical result.
        Expr qualified = new Expr.Binary(BinOp.EQ, ref("DM.DMVAL", OperandKind.DOTTED_REF),
                ref("AVAL", OperandKind.COLUMN));

        BitSet unq = NativeExprEvaluator.evaluate(unqualified, ctx);
        BitSet qua = NativeExprEvaluator.evaluate(qualified, ctx);

        // ⭐⭐ INVERTED 2026-09-21. The old assertions were bits(0, 2) for the unqualified form
        // and unq == qua -- i.e. "qualified and unqualified foreign references behave identically".
        // That equivalence IS what the ruling abolishes: an unqualified name means the PRIMARY
        // domain, a qualified one names its dataset, and conflating them is the defect.
        // ⇒ The unqualified LHS resolves against a primary that has no DMVAL, so it folds to the
        // absent-column constant and the comparison decides nothing; the QUALIFIED form is
        // untouched and still reads the join, which is the half that must keep working.
        assertEquals(bits(), unq,
                "an unqualified name resolves against the PRIMARY only -- absent here");
        assertEquals(bits(0, 2), qua,
                "and the QUALIFIED form still reads the join: that path is deliberately unchanged");
    }


    @Test
    void genuinelyMissingNameStillEmpty()
    {
        IDataTable primary = MockTable.of().col("AVAL", "1", "2").build();
        IDataTable dm = MockTable.of().name("DM").col("DMVAL", "1", "2").build();
        DatasetResolver resolver = ds -> "DM".equals(ds) ? dm : null;
        JoinLookup lookup = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                int idx = dm.getMetaData().getColumnIndex(columnName);
                return TextJoinLookups.cell(
                        idx < 0 ? null : dm.getColumn(idx).getDataValue(row).getValueAsString());
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }
        };
        EvaluationContext ctx = EvaluationContext.builder().table(primary).datasetResolver(resolver)
                .mergedView(ExecCalls.joinsView(Map.of("DM", lookup))).build();

        // GHOST is in neither the primary table nor DM → empty BitSet.
        Expr e = new Expr.Binary(BinOp.EQ, ref("GHOST", OperandKind.COLUMN),
                new Expr.Lit(Expr.LitKind.STRING, "1"));
        assertEquals(new BitSet(), NativeExprEvaluator.evaluate(e, ctx));
    }

}
