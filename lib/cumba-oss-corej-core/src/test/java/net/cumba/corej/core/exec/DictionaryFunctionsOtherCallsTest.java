package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import org.junit.jupiter.api.Test;

/**
 * The two MedDRA load-time seams of {@link DictionaryFunctions} judge their own calls only: a call
 * of a registered function with fewer parameters than the dictionary {@code type} slot is no MedDRA
 * call and passes untouched (it has no third argument to read).
 */
class DictionaryFunctionsOtherCallsTest
{

    /** {@code split_by(x, delimiter)}: two parameters, no type slot — nothing to judge. */
    @Test
    void aTwoParameterCallIsNotJudged()
    {
        assertEquals(2, FunctionRegistry.descriptor("split_by").parameters().size(),
                "the fixture binds exactly two parameters");
        Expr.Call call = (Expr.Call) CheckExpressionParser.parse("split_by(AETERM, \";\")");
        DictionaryFunctions.checkLevels(call);
        DictionaryFunctions.checkPairLevels(call);
    }

}
