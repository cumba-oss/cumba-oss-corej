package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * The execution memo of an aggregate call ({@code ExprCompiler.aggregatePlan}, Pack CJ-2 W3: the
 * KIND survivors of {@code memoisableColumns}): two readers of the same call in one execution share
 * one provider round-trip when every argument is a plain column or a literal — a list of plain
 * literals included.
 */
class ExprCompilerAggregateMemoTest
{

    /** A Library fake counting its codelist reads; every other answer is empty. */
    private static final class CountingLibrary implements MetadataProvider
    {

        int asked;

        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            asked++;
            return List.of("A", "B");
        }


        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            asked++;
            return List.of("C1");
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }

    /** Evaluates {@code text} twice in ONE execution context; the provider reads it took. */
    private static int askedForTwoReaders(String text)
    {
        CountingLibrary library = new CountingLibrary();
        EvaluationContext ctx = EvaluationContext.builder()
                .table(RealTables.of("TS").str("TSVCDREF", "CDISC").str("TSVCDVER", "2024-09-27")
                        .build())
                .libraryProvider(library).domainPrefix("TS").variableWildcardPrefix("TS").build();
        Expr call = CheckExpressionParser.parse(text);
        assertNotNull(ExprCompiler.evaluateValueExpression(call, ctx));
        assertNotNull(ExprCompiler.evaluateValueExpression(call, ctx));
        return library.asked;
    }


    @Test
    void aCallOverAListOfPlainLiteralsIsAskedOnce()
    {
        assertEquals(1, askedForTwoReaders(
                "codelist_terms(codelists=[\"SPEC\"], level=\"term\", returntype=\"value\")"));
    }


    @Test
    void aCallOverPlainColumnsIsAskedOnce()
    {
        assertEquals(1, askedForTwoReaders(
                "get_codelist_attributes(TSVCDREF, TSVCDVER, ct_attribute=\"Term CCODE\")"));
    }


    /**
     * Review LOW-2 of CJ-2 W3: the memo is for plain columns and literals only. An argument that is
     * a {@code $} binding reads a value the memo key does not capture, so two readers ask twice —
     * the other direction of the {@code COLUMN || DOTTED_REF} kind test, which a negated DOTTED_REF
     * half would switch the memo ON for.
     */
    @Test
    void aCallReadingABindingIsNotMemoisedSoEachReaderAsks()
    {
        CountingLibrary library = new CountingLibrary();
        EvaluationContext ctx = EvaluationContext.builder()
                .table(RealTables.of("TS").str("TSVCDREF", "CDISC").str("TSVCDVER", "2024-09-27")
                        .build())
                .libraryProvider(library).domainPrefix("TS").variableWildcardPrefix("TS")
                .variables(Map.of("$cl", List.of("SPEC"))).build();
        Expr call = CheckExpressionParser
                .parse("codelist_terms(codelists=$cl, level=\"term\", returntype=\"value\")");
        assertNotNull(ExprCompiler.evaluateValueExpression(call, ctx));
        assertNotNull(ExprCompiler.evaluateValueExpression(call, ctx));
        assertEquals(2, library.asked);
    }
}
