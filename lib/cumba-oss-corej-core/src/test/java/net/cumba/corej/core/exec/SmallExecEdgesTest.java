package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Edges of small exec helpers, each pinned on its own: the TIG leg after a leading slash, a
 * dot-qualified text whose dataset half is empty, a prefix resolution whose result does not
 * classify, and the data type of a column that declares none.
 */
class SmallExecEdgesTest
{

    /** {@link TigLegs#legOf}: the leg is what follows the LAST slash, a leading one included. */
    @Test
    void aLegAfterALeadingSlashIsTheLeg()
    {
        assertEquals("sdtm", TigLegs.legOf("/SDTM"));
        assertNull(TigLegs.legOf("1-0/"), "control: nothing after the slash");
    }


    /**
     * {@code CheckConditionTransformer.resolveTextWildcard}: a dot-qualified text resolves its
     * column half on the variable prefix even when its dataset half is empty.
     */
    @Test
    void aDotQualifiedTextWithAnEmptyDatasetHalfResolvesItsColumnHalf()
    {
        assertEquals(".AESEQ", CheckConditionTransformer.resolveTextWildcard(".--SEQ", "AE", "AE"));
    }


    /**
     * {@link ExprPrefixResolver#resolve}: a resolution that does not classify as an operand (a bare
     * {@code --} on the empty SUPP prefix) keeps the source reference's kind.
     */
    @Test
    void anUnclassifiableResolutionKeepsTheSourceKind()
    {
        Expr resolved = ExprPrefixResolver.resolve(new Expr.Ref("--", OperandKind.WILDCARD_COLUMN),
                "", "SUPPAE");
        assertEquals(new Expr.Ref("", OperandKind.WILDCARD_COLUMN), resolved);
    }


    /** A table of one typed and one type-less column, no rows. */
    private static IDataTable typeless()
    {
        DataTableMeta meta = DataTableMeta.builder().name("XX").label("XX")
                .columns(new DataTableColumnMeta[]
                {
                        DataTableColumnMeta.builder().index(0).name("XXTERM").label("Term")
                                .type(DataValueType.STRING).build(),
                        DataTableColumnMeta.builder().index(1).name("XXRAW").label("Raw").build()
                }).rowCount(0).totalRowCount(0).build();
        return new IDataTable()
        {

            @Override
            public DataTableMeta getMetaData()
            {
                return meta;
            }


            @Override
            public long getRowCount()
            {
                return 0;
            }


            @Override
            public @Nullable Object getValue(long aRow, int aColumn)
            {
                throw new IndexOutOfBoundsException("no rows");
            }
        };
    }


    /**
     * {@link VariableMetadataResult#build}: a column declaring no data type has no
     * {@code data_type} answer (it is left out), while a typed one answers its kind.
     */
    @Test
    void aColumnDeclaringNoTypeHasNoDataTypeAnswer()
    {
        IDataTable xx = typeless();
        VariableMetadataResult result = VariableMetadataResult
                .build(name -> "XX".equalsIgnoreCase(name) ? xx : null, "XX", "data_type", null);
        assertEquals("Char", result.getForVariable("XXTERM"));
        assertNull(result.getForVariable("XXRAW"));
    }
}
