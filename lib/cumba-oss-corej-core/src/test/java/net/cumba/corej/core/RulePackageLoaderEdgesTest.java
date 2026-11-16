package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * Load-time surfaces of {@link RulePackageLoader} that only a rule of a particular shape reaches: a
 * collected-date producer misplaced in a {@code Match_Datasets} Filter, the term-presence
 * idempotence of the injected availability gate, a cursor-reading Precondition beside an
 * {@code all_*} expansion, a qualified {@code group=} member in a binding the Check never reads,
 * and the non-executable operand at any depth.
 */
class RulePackageLoaderEdgesTest
{

    private static String esc(String aText)
    {
        return aText.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    private static Rule load(String aRuleJson) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("{\"rules\":{\"T\":" + aRuleJson + "}}")
                .getRules().get("T");
        assertNotNull(rule);
        return rule;
    }


    private static String preconditionText(Rule aRule)
    {
        return aRule.getPrecondition() instanceof CheckConditionExpression expression
                ? expression.source()
                : String.valueOf(aRule.getPrecondition());
    }

    // -----------------------------------------------------------------------
    // validateMissingValuesPolarity: the Filter's collected-date positions
    // -----------------------------------------------------------------------


    /**
     * DS-D2: a collected-date producer outside the positions whose consumer reads its value object
     * is the rule's load error in a {@code Match_Datasets} Filter too, also where the compiler
     * meets it only at evaluation — a grouped aggregate's target, a {@code sequence} /
     * {@code distinct} target, a {@code filter=} condition — so the loader's walk of the authored
     * Filter is its only judge at load. The same producer as a date comparison operand loads.
     */
    @Test
    void aMisplacedCollectedDateInAFilterIsALoadError() throws IOException
    {
        String refusal = "date(…, format=…) is read only as an operand of a date / time comparison";
        String date = "date(RFSTDTC, format=\"DD-MON-YYYY\")";
        for (String filter : new String[]
        {
                "upper(" + date + ") == \"X\"",
                "max_date(" + date + ", group=[USUBJID]) == RFSTDTC",
                "distinct(" + date + ", group=[USUBJID]) == [\"x\"]",
                "sequence(" + date + ", by=[USUBJID]) > 1",
                "record_count(group=[USUBJID], filter=(upper(" + date + ") == \"X\")) > 1"
        })
        {
            String misplaced = filterRule(filter).getLoadError();
            assertNotNull(misplaced, filter);
            assertTrue(misplaced.contains(refusal), () -> filter + ": " + misplaced);
        }
        String admitted = filterRule("date(RFSTDTC, format=\"DD-MON-YYYY\") < "
                + "date(RFENDTC, format=\"DD-MON-YYYY\")").getLoadError();
        assertTrue(admitted == null || !admitted.contains(refusal), admitted);
    }


    private static Rule filterRule(String aFilter) throws IOException
    {
        return load("{\"Core\":{\"Id\":\"T\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],\"Filter\":\""
                + esc(aFilter) + "\"}],\"Check\":{\"expression\":\"AETERM == DM.ARM\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
    }

    // -----------------------------------------------------------------------
    // injectInlineOperationGates: idempotent by term presence
    // -----------------------------------------------------------------------


    /**
     * The injected gate is idempotent by term presence: re-running the pass over a rule whose
     * Precondition already holds every term the Check demands — an {@code and} of two terms, or a
     * single term — injects nothing and leaves the Precondition as it was.
     */
    @Test
    void reRunningTheGateInjectionOverAGatedRuleAddsNothing() throws IOException
    {
        Rule both = load("{\"Core\":{\"Id\":\"T\"},"
                + "\"Check\":{\"expression\":\"domain_is_custom() == false\"}}");
        assertEquals("library_available() and available(domain_is_custom())",
                preconditionText(both));
        both.setInjectedPreconditionGates(null);
        RulePackageLoader.injectInlineOperationGates(both);
        assertEquals("library_available() and available(domain_is_custom())",
                preconditionText(both));
        assertNull(both.getInjectedPreconditionGates());

        Rule single = load("{\"Core\":{\"Id\":\"T\"},"
                + "\"Check\":{\"expression\":\"empty(dataset_class_from_library())\"}}");
        assertEquals("library_available()", preconditionText(single));
        single.setInjectedPreconditionGates(null);
        RulePackageLoader.injectInlineOperationGates(single);
        assertEquals("library_available()", preconditionText(single));
        assertNull(single.getInjectedPreconditionGates());
    }

    // -----------------------------------------------------------------------
    // checkExpansionAndCursorAreExclusive: the Precondition is the third surface
    // -----------------------------------------------------------------------


    /**
     * An {@code all_*} expansion and the variable cursor multiply, and the Precondition is a
     * surface of its own: a Check with no cursor beside an engine-written Precondition that reads
     * it is refused when the levels are installed, exactly as a cursor-reading Check is; the same
     * rule without that Precondition installs clean.
     */
    @Test
    void aCursorReadingPreconditionBesideAnAllVariablesExpansionIsRefused() throws IOException
    {
        Rule rule = load("{\"Core\":{\"Id\":\"T\"},"
                + "\"Expansion\":[{\"token\":\"&VAR&\",\"over\":\"all_variables\"}],"
                + "\"Check\":{\"all\":[{\"expression\":\"not empty(AETERM)\"}]},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertNotNull(rule.getCheckExpr());
        rule.setCheckExpr(null);
        String cursor = "varname() == \"AETERM\"";
        rule.setPrecondition(
                new CheckConditionExpression(CheckExpressionParser.parse(cursor), cursor));
        RulePackageLoader.installNativeExpr(rule);
        String error = rule.getLoadError();
        assertNotNull(error, "the Precondition's cursor multiplies with the expansion");
        assertTrue(error.startsWith("[T] Expansion over 'all_variables' on a rule whose Check"
                + " also reads the variable cursor"), error);
    }

    // -----------------------------------------------------------------------
    // checkQualifiedGroupMembers: a binding the Check never reads
    // -----------------------------------------------------------------------


    /**
     * D-SRC: a qualified {@code group=} member naming no {@code Match_Datasets} entry is the load
     * error also in a binding the Check never reads (it is read only as an {@code Output_Variables}
     * column), not only in one the Check inlines.
     */
    @Test
    void anUndeclaredQualifierInABindingOnlyTheReportReadsIsALoadError() throws IOException
    {
        String binding = "read_value(RPRFDY, domain=\"TP\", group=[XX.RPATHCD, RPHASE],"
                + " mode=\"MAX\")";
        Rule rule = load("{\"Core\":{\"Id\":\"T\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"" + esc(binding) + "\"}],"
                + "\"Check\":{\"expression\":\"not empty(USUBJID)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\",\"$v\"]}}");
        String error = rule.getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("group= member XX.RPATHCD names no Match_Datasets entry XX"),
                error);
    }

    // -----------------------------------------------------------------------
    // collectNonExecutableOperandRefs: R-P4 at any depth
    // -----------------------------------------------------------------------


    /**
     * R-P4: the non-executable operand {@code dataset_metadata} is the loader's own load error,
     * naming it as not executable, wherever it stands — at the top of a comparison and nested in a
     * call's argument.
     */
    @Test
    void theNonExecutableOperandIsRefusedAtAnyDepth() throws IOException
    {
        for (String check : new String[]
        {
                "dataset_metadata == \"x\"", "empty(dataset_metadata)",
                "not empty(AETERM) and empty(dataset_metadata)"
        })
        {
            Rule rule = load("{\"Core\":{\"Id\":\"T\"},\"Sensitivity\":\"Dataset\","
                    + "\"Check\":{\"expression\":\"" + esc(check) + "\"},"
                    + "\"Outcome\":{\"Message\":\"m\"}}");
            String error = rule.getLoadError();
            assertNotNull(error, check);
            assertTrue(error.contains("[T] Check uses operand 'dataset_metadata' which is not"
                    + " executable (no resolution on any engine; previously a silent no-op)"),
                    () -> check + ": " + error);
        }
    }
}
