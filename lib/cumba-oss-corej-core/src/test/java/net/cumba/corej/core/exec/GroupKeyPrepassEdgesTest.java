package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link GroupKeyPrepass} edges {@code GroupKeyPrepassTest} leaves open: which bindings the pass
 * counts as read (a reported binding, a transitive chain, a reference inside a list literal, a
 * binding only another unread binding references), where a site's enclosing {@code domain=} scope
 * comes from, and the nested-site decision when no row reaches the read.
 */
class GroupKeyPrepassEdgesTest
{

    private static final String RULE_ID = "T-GKE";

    private static final String SITE = "max(VAL, domain=\"D\", group=[USUBJID])";

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    /**
     * A Record rule over P: bindings as name / expression pairs, Output_Variables beside USUBJID.
     */
    private static Rule rule(List<String> aBindings, String aCheck, String... aOutputs)
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < aBindings.size(); i += 2)
        {
            b.append(i == 0 ? "" : ",").append("{\"name\":\"").append(aBindings.get(i))
                    .append("\",\"expression\":\"").append(esc(aBindings.get(i + 1))).append("\"}");
        }
        StringBuilder out = new StringBuilder("\"USUBJID\"");
        for (String o : aOutputs)
        {
            out.append(",\"").append(o).append('"');
        }
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"" + RULE_ID + "\"},"
                + "\"Sensitivity\":\"Record\",\"Match_Datasets\":[],\"Bindings\":[" + b
                + "],\"Check\":{\"expression\":\"" + esc(aCheck) + "\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[" + out + "]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
            assertNull(rule.getLoadError(), rule.getLoadError());
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /** Installs a Precondition that references {@code aSource}'s bindings (never a root). */
    private static Rule withPrecondition(Rule aRule, String aSource)
    {
        Expr expr = CheckExpressionParser.parse(aSource);
        aRule.setPrecondition(new CheckConditionExpression(expr, aSource));
        aRule.setPreconditionExpr(expr);
        return aRule;
    }


    private static IDataTable p()
    {
        return RealTables.of("P").str("USUBJID", "S1", "S2").str("VISIT", "1", "1").build();
    }


    private static List<GroupKeyPrepass.GroupKeySite> sites(Rule aRule)
    {
        EvaluationContext ctx = EvaluationContext.builder().table(p()).ruleId(RULE_ID).build();
        return assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> GroupKeyPrepass.sites(aRule, ctx, null));
    }


    private static List<String> printed(List<GroupKeyPrepass.GroupKeySite> aSites)
    {
        return aSites.stream().map(s -> net.cumba.corej.core.expr.ExpressionPrinter.print(s.call()))
                .toList();
    }


    /**
     * A binding the Outcome reports is read (its finding prints it) even when something that is not
     * a root — here the Precondition — also references it.
     */
    @Test
    void aReportedBindingIsRead()
    {
        Rule rule = withPrecondition(rule(List.of("$v", SITE), "empty(VISIT)", "$v"),
                "not empty($v)");
        assertEquals(List.of(SITE), printed(sites(rule)));
        Rule unreported = withPrecondition(rule(List.of("$v", SITE), "empty(VISIT)"),
                "not empty($v)");
        assertEquals(List.of(), printed(sites(unreported)),
                "control: neither reported nor read by a root");
    }


    /**
     * A binding that only another binding references is referenced: when that other binding is not
     * read either (the Precondition alone names it), neither is a site.
     */
    @Test
    void aBindingOnlyAnUnreadBindingReferencesIsNotRead()
    {
        Rule rule = withPrecondition(
                rule(List.of("$v", SITE, "$w", "coalesce($v, 0)"), "empty(VISIT)"),
                "not empty($w)");
        assertEquals(List.of(), printed(sites(rule)));
    }


    /** The read set is closed transitively: a root reads $a, $a reads $b, $b reads $c. */
    @Test
    void theReadBindingsAreClosedTransitively()
    {
        Rule rule = rule(List.of("$c", SITE, "$b", "coalesce($c, 0)", "$a", "coalesce($b, 0)"),
                "$a > 0");
        assertEquals(List.of(SITE), printed(sites(rule)));
    }


    /**
     * Only a grouped-family call naming {@code domain=} is a scope: a site under a plain call
     * ({@code empty(…)}) is a top-level site with no enclosing scope.
     */
    @Test
    void aPlainCallIsNoScope()
    {
        List<GroupKeyPrepass.GroupKeySite> sites = sites(
                rule(List.of(), "empty(VISIT) and not empty(" + SITE + ")"));
        assertEquals(1, sites.size());
        assertEquals(List.of(), sites.get(0).scopes());
    }

    // ------------------------------------------------------------------ nested, no row reaches

    private static final String NESTED = "min_date(min_date(EXSTDTC, domain=\"EX\","
            + " group=[POOLID, SETCD]), domain=\"POOLDEF\", group=[USUBJID])";

    private static RuleExecutionResult run(Rule aRule, IDataTable... aOthers)
    {
        IDataTable primary = p();
        IDataTable[] all = new IDataTable[aOthers.length + 1];
        all[0] = primary;
        System.arraycopy(aOthers, 0, all, 1, aOthers.length);
        return assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> RuleRunnerCalls.execute(aRule, primary, RealTables.inventoryOf(all)));
    }


    /**
     * A nested site whose {@code group=} is a spliced {@code $}-list is left to its read (the
     * splice resolves only there): on valid data where no row reaches the read, the rule runs.
     */
    @Test
    void aNestedSplicedSiteIsLeftToItsRead()
    {
        Rule rule = rule(List.of("$names", "[POOLID]"),
                "empty(VISIT) and not empty(min_date("
                        + "min_date(EXSTDTC, domain=\"EX\", group=$names), domain=\"POOLDEF\","
                        + " group=[USUBJID]))");
        IDataTable pooldef = RealTables.of("POOLDEF").str("USUBJID", "S1").str("POOLID", "P1")
                .build();
        IDataTable exPool = RealTables.of("EX").str("POOLID", "P1").str("EXSTDTC", "2020-01-01")
                .build();
        RuleExecutionResult result = run(rule, pooldef, exPool);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
    }


    @Test
    void aNestedSiteNoRowReachesIsStillDecided()
    {
        Rule rule = rule(List.of(), "empty(VISIT) and not empty(" + NESTED + ")");
        IDataTable pooldef = RealTables.of("POOLDEF").str("USUBJID", "S1").str("POOLID", "P1")
                .str("SETCD", "A").build();
        IDataTable exNoPool = RealTables.of("EX").str("EXSTDTC", "2020-01-01").build();
        RuleExecutionResult result = run(rule, pooldef, exNoPool);
        assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), result.getStatusMessage());
        assertTrue(
                result.getStatusMessage().contains("min_date group= over 'EX' has no usable key"),
                result.getStatusMessage());
        IDataTable exPool = RealTables.of("EX").str("POOLID", "P1").str("SETCD", "A")
                .str("EXSTDTC", "2020-01-01").build();
        RuleExecutionResult valid = run(rule, pooldef, exPool);
        assertEquals(RuleExecutionStatus.EXECUTED, valid.getStatus(), valid.getStatusMessage());
    }
}
