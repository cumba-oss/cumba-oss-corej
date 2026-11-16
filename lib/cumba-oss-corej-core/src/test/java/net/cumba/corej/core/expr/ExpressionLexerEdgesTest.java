package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.regex.Pattern;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * Bounded pins for the lexer's identifier arms that consume a {@code ${…}} template or an
 * {@code &NAME&} expansion token whole (each arm must advance), and for the replacement scan of a
 * substitution literal.
 */
class ExpressionLexerEdgesTest
{

    private static final Duration BOUND = Duration.ofSeconds(2);

    /** An identifier holding a {@code ${…}} template is one reference, the template verbatim. */
    @Test
    void aSubstitutionTemplateIsConsumedWithItsIdentifier()
    {
        Expr e = assertTimeoutPreemptively(BOUND,
                () -> CheckExpressionParser.parse("AE${X} == \"a\""));
        Expr.Binary b = assertInstanceOf(Expr.Binary.class, e);
        assertEquals("AE${X}", assertInstanceOf(Expr.Ref.class, b.left()).name());
    }


    /** An identifier holding an {@code &NAME&} token is one reference, the token verbatim. */
    @Test
    void anExpansionTokenIsConsumedWithItsIdentifier()
    {
        Expr e = assertTimeoutPreemptively(BOUND,
                () -> CheckExpressionParser.parse("&DOM&SEQ == \"a\""));
        Expr.Binary b = assertInstanceOf(Expr.Binary.class, e);
        assertEquals("&DOM&SEQ", assertInstanceOf(Expr.Ref.class, b.left()).name());
    }


    /** A replacement of plain characters around a group reference is complete. */
    @Test
    void aPlainReplacementHasNoProblem()
    {
        assertNull(assertTimeoutPreemptively(BOUND,
                () -> SubstitutionReplacement.problem(Pattern.compile("(a)b"), "x$1y")));
    }

}
