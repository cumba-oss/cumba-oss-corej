package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import org.junit.jupiter.api.Test;

/**
 * {@link RulePackageLoader} entry points another module calls and no core test reached (CJ-2 W6):
 * the level-taking {@code loadFromString} (the rule editor's assembler) and
 * {@code joinKeyDeclarationErrors} (the corpus's {@code RuleScaffold}).
 */
class RulePackageLoaderReachTest
{

    private static String rule(String requirements)
    {
        return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-JK\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Requirements\":{\"Variables\":{" + requirements + "}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]},"
                + "\"Check\":{\"expression\":\"not empty(USUBJID)\"}}}}";
    }


    @Test
    void theLevelTakingLoadLoadsThePackageAsThePlainLoadDoes() throws IOException
    {
        String json = rule("\"All\":[\"USUBJID\"],\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]");
        RulePackage atDebug = RulePackageLoader.loadFromString(json, System.Logger.Level.DEBUG);
        assertNotNull(atDebug);
        Rule rule = atDebug.getRules().get("x");
        assertNotNull(rule);
        assertEquals("T-JK", rule.effectiveId());
        assertEquals(RulePackageLoader.loadFromString(json).getRules().get("x").getLoadError(),
                rule.getLoadError());
        assertNotNull(rule.getCheckExpr(), "the Check compiled: " + rule.getLoadError());
    }


    @Test
    void joinKeyDeclarationErrorsReportsAnUndeclaredKeyAndNothingForADeclaredOne()
        throws IOException
    {
        Rule declared = RulePackageLoader
                .loadFromString(rule(
                        "\"All\":[\"USUBJID\"],\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]"))
                .getRules().get("x");
        assertEquals(List.of(), RulePackageLoader.joinKeyDeclarationErrors(declared));

        Rule undeclared = RulePackageLoader
                .loadFromString(rule("\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]")).getRules()
                .get("x");
        List<String> errors = RulePackageLoader.joinKeyDeclarationErrors(undeclared);
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().contains("[T-JK] Match_Datasets")
                && errors.getFirst().contains("USUBJID") && errors.getFirst().contains("first key"),
                errors.getFirst());
        assertTrue(undeclared.getLoadError().contains(errors.getFirst()),
                "the value form reports what the load reported: " + undeclared.getLoadError());
    }
}
