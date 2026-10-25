package net.cumba.corej.core;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The loader's boundaries and index arithmetic (Pack CJ-2 W7, the BOUND / IDX / MATH rows of
 * {@link RulePackageLoader}): the combined-file name split, the alias walk's hop bound, the
 * cross-group duplicate warning, a leading dot on a key's or a scope entry's variable half, the key
 * / qualifier index walk and the qualified-source checks of the first entry. Each is asserted on
 * both sides of its bound.
 */
class RulePackageLoaderBoundaryTest
{

    private static final String ID = "T-W7E";

    private static String packageOf(String ruleBody)
    {
        return "{\"rules\":{\"rule-1\":{\"Core\":{\"Id\":\"" + ID + "\"}," + ruleBody
                + ",\"Outcome\":{\"Message\":\"m\"}}}}";
    }


    private static Rule load(String ruleBody) throws IOException
    {
        return RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(packageOf(ruleBody)))
                .getRules().values().iterator().next();
    }

    private static final String CHECK = "\"Check\":{\"expression\":\""
            + NEUTRAL_CHECK.replace("\"", "\\\"") + "\"}";

    // -----------------------------------------------------------------------
    // loadCombined: the dash that splits standard and version has text on both sides
    // -----------------------------------------------------------------------

    @Test
    void aCombinedNameWithAnEmptyStandardOrVersionIsRefusedByName(@TempDir Path dir)
    {
        IOException noStandard = assertThrows(IOException.class,
                () -> RulePackageLoader.loadCombined(dir.resolve("rules--3-4.json")));
        assertEquals("cannot parse standard-version from: rules--3-4.json",
                noStandard.getMessage());
        IOException noVersion = assertThrows(IOException.class,
                () -> RulePackageLoader.loadCombined(dir.resolve("rules-sdtmig-.json")));
        assertEquals("cannot parse standard-version from: rules-sdtmig-.json",
                noVersion.getMessage());
    }

    // -----------------------------------------------------------------------
    // heldExpression: the alias walk (re-run after a CHECKER_FAILURE)
    // -----------------------------------------------------------------------


    private static Rule loaded() throws IOException
    {
        Rule rule = load(CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static CompiledBinding binding(String name, String expression)
    {
        return new CompiledBinding(name, CheckExpressionParser.parse(expression), List.of(), null);
    }


    /**
     * A condition reached through 64 alias hops ({@code $c64: $c63}, …, {@code $c1: $c0}, then
     * {@code $c0}'s own condition) is a condition at a condition position: nothing is refused.
     */
    @Test
    void aConditionBehind64AliasHopsIsAccepted() throws IOException
    {
        Rule rule = loaded();
        List<CompiledBinding> chain = new ArrayList<>();
        chain.add(binding("$c0", "AESEQ > 1"));
        for (int k = 1; k <= 64; k++)
        {
            chain.add(binding("$c" + k, "$c" + (k - 1)));
        }
        rule.setCompiledBindings(chain);
        assertFalse(
                RulePackageLoader.rerunSeamsUnjudged(rule,
                        List.of(CheckExpressionParser.parse("not $c64")), null),
                rule.getLoadError());
        assertNull(rule.getLoadError());
    }


    /**
     * CJ-2 C138, BF-Q2 (a): the alias walk is bounded by the binding count, not by 64 hops — a
     * legal, acyclic chain of 70 aliases is still a condition (it was refused as "not a boolean
     * condition": the walk stopped holding a {@code $} reference).
     */
    @Test
    void aConditionBehind70AliasHopsIsAccepted() throws IOException
    {
        Rule rule = loaded();
        List<CompiledBinding> chain = new ArrayList<>();
        chain.add(binding("$c0", "AESEQ > 1"));
        for (int k = 1; k <= 70; k++)
        {
            chain.add(binding("$c" + k, "$c" + (k - 1)));
        }
        rule.setCompiledBindings(chain);
        assertFalse(
                RulePackageLoader.rerunSeamsUnjudged(rule,
                        List.of(CheckExpressionParser.parse("not $c70")), null),
                rule.getLoadError());
        assertNull(rule.getLoadError());
    }


    /**
     * A cyclic alias pair (stage A's error, which the re-run path did not see) ends the walk at the
     * bound: the held reference is no condition and the bare reference is refused — the walk
     * terminates.
     */
    @Test
    void aCyclicAliasPairIsRefusedAndTheWalkTerminates() throws IOException
    {
        Rule rule = loaded();
        rule.setCompiledBindings(List.of(binding("$a", "$b"), binding("$b", "$a")));
        assertTrue(assertTimeoutPreemptively(Duration.ofSeconds(3), () -> RulePackageLoader
                .rerunSeamsUnjudged(rule, List.of(CheckExpressionParser.parse("not $a")), null)));
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains("'$a'"), rule.getLoadError());
    }

    // -----------------------------------------------------------------------
    // warnOnCrossGroupDuplicates: groups that are not neighbours
    // -----------------------------------------------------------------------


    @Test
    void aDuplicateAcrossNonAdjacentGroupsWarnsNamingBothGroups() throws IOException
    {
        Rule rule = load("\"Requirements\":{\"Variables\":{\"All_Or_None\":"
                + "[[\"VISITDY\",\"TV.VISITDY\"],[\"VISIT\",\"TV.VISIT\"],"
                + "[\"VISITDY\",\"SUPPSV.VISITDY\"]]}}," + CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        String warning = rule.getLoadWarning();
        assertNotNull(warning, "a duplicate in groups 1 and 3 warns");
        assertTrue(warning.contains("variable 'VISITDY' appears in group 1 and again in group 3"),
                warning);
    }

    // -----------------------------------------------------------------------
    // checkSuppKeys / checkVariableScopeEntry: a dot at the very start is a dot
    // -----------------------------------------------------------------------


    @Test
    void aLeadingDotOnASuppKeysRightSideIsALoadErrorNamingIt() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Supp_Keys\":[{\"left\":\"USUBJID\","
                + "\"right\":\".USUBJID\"}]," + CHECK);
        // owner ruling C128 (2026-10-23): a name starting with a dot is a load error everywhere —
        // the reason text changes with that fix, so only the refusal and the name are asserted
        String error = rule.getLoadError();
        assertNotNull(error, "a leading-dot Supp_Keys side is refused at load");
        assertTrue(error.contains("[" + ID + "]") && error.contains("'.USUBJID'"), error);
    }


    @Test
    void aQualifiedEntryWhoseVariableHalfStartsWithADotCarriesTwoDots() throws IOException
    {
        Rule rule = load("\"Requirements\":{\"Variables\":{\"All\":[\"AE..AETERM\"]}}," + CHECK);
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains("[" + ID + "]")
                && rule.getLoadError().contains("'AE..AETERM'"), rule.getLoadError());
    }

    // -----------------------------------------------------------------------
    // checkQualifiedKeys: the key / qualifier walk over a sided element with no left side
    // -----------------------------------------------------------------------


    @Test
    void aSidedKeyWithNoLeftSideBeforeAQualifiedKeyLoadsWithItsOwnError() throws IOException
    {
        Rule rule = load("\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]},"
                + "{\"Name\":\"TP\",\"Keys\":[{\"right\":\"TPSEQ\"},\"DM.RPATHCD\"]}]," + CHECK);
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains(
                "[" + ID + "] Match_Datasets entry 'TP' has a" + " malformed Keys element: "),
                rule.getLoadError());
    }

    // -----------------------------------------------------------------------
    // qualifiedSourceError: the first entry (index 0) names itself
    // -----------------------------------------------------------------------


    @Test
    void theFirstEntrysKeyNamingTheFirstEntryNamesItsOwnEntry()
    {
        MatchDataset dm = new MatchDataset();
        dm.setName("DM");
        assertEquals(
                "names its own entry — the qualifier is where the RECORD-side value comes from"
                        + " (an earlier entry); the joined side is the unqualified ARM",
                RulePackageLoader.qualifiedSourceError(List.of(dm), "DM", "DM.ARM", 0));
    }
}
