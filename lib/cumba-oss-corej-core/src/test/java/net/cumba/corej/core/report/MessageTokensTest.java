package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleSpecialiser;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-corej-rule-per-domain-copies} MD-12: a message token {@code --X} is resolved
 * only where the rule's specialised Check read {@code --X} at a name slot on the dataset in hand —
 * one test per class of the plan's P0-B classification of the corpus messages: a variable the Check
 * reads (GENERAL), one it does not read (CHECK-UNREAD), a quoted {@code "--"} (QUOTED), a
 * dataset-name {@code SUPP--} (DSNAME), a SUPP dataset's empty prefix, a RELREC {@code --SEQ}, an
 * AP dataset's suffix, the ADaM {@code key_variable="--SEQ"} of another dataset, and an
 * unspecialised (null prefix) rule. Each resolution goes through the real {@link RuleSpecialiser} —
 * the map the report reads is the one the specialiser recorded. Only a COREJ family's message
 * resolves (MD-1; RV-P51T2a MED-1): a publisher rule keeps its sheet row's text.
 */
class MessageTokensTest
{

    private static Rule rule(String aCheck) throws IOException
    {
        return rule("COREJ-TEST-MD12", aCheck);
    }


    private static Rule rule(String aId, String aCheck) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"" + aId + "\"},"
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules())
                .get("x");
        assertNull(Objects.requireNonNull(rule).getLoadError(), rule.getLoadError());
        return rule;
    }


    /** The message as the report resolves it for {@code aRule} specialised on the table. */
    private static @Nullable String message(Rule aRule, IDataTable aTable, @Nullable String aDomain,
            String aMessage)
    {
        Rule specialised = Objects
                .requireNonNull(RuleSpecialiser.specialise(aRule, aTable, aDomain));
        return MessageTokens.resolve(specialised, aMessage);
    }


    private static IDataTable lb()
    {
        return MockTable.of().name("LB").col("DOMAIN", "LB").col("LBSTAT", "NOT DONE")
                .col("LBREASND", "").col("LBORRES", "").build();
    }


    @Test
    void aTokenTheCheckReadsIsTheNameItResolvedTo() throws IOException
    {
        Rule rule = rule("--STAT == \"NOT DONE\" and empty(--REASND)");
        assertEquals("LBREASND is empty although LBSTAT is NOT DONE",
                message(rule, lb(), "LB", "--REASND is empty although --STAT is NOT DONE"));
    }


    @Test
    void aTokenTheCheckDoesNotReadStaysAsWritten() throws IOException
    {
        Rule rule = rule("--STAT == \"NOT DONE\"");
        assertEquals("LBSTAT is NOT DONE, so --ORRES must be empty",
                message(rule, lb(), "LB", "--STAT is NOT DONE, so --ORRES must be empty"));
    }


    @Test
    void aQuotedSpanStaysAsWrittenEvenForATokenTheCheckReads() throws IOException
    {
        Rule rule = rule("--STAT == \"NOT DONE\"");
        String written = "A variable name still holds the \"--\" placeholder; \"--STAT\" names"
                + " --STAT";
        assertEquals("A variable name still holds the \"--\" placeholder; \"--STAT\" names LBSTAT",
                message(rule, lb(), "LB", written));
    }


    @Test
    void aDatasetNameTokenIsNoVariableToken() throws IOException
    {
        Rule rule = rule("--STAT == \"NOT DONE\"");
        assertEquals("the SUPP-- dataset of LBSTAT",
                message(rule, lb(), "LB", "the SUPP-- dataset of --STAT"));
    }


    @Test
    void aSuppDatasetsEmptyPrefixLeavesTheWholeTextLiteral() throws IOException
    {
        Rule rule = rule("var_exists(\"--QNAM\") and not empty(QVAL)");
        IDataTable supp = MockTable.of().name("SUPPLB").col("RDOMAIN", "LB").col("QNAM", "X")
                .col("QVAL", "1").build();
        String written = "--QNAM is labelled but --QNAM has no value";
        assertSame(written, message(rule, supp, "SUPPLB", written));
    }


    @Test
    void aRelationshipDatasetsDomainCodeIsNeverSubstituted() throws IOException
    {
        Rule rule = rule("var_exists(\"--SEQ\") and not empty(IDVAR)");
        IDataTable relrec = MockTable.of().name("RELREC").col("RDOMAIN", "AE").col("IDVAR", "AESEQ")
                .build();
        String written = "IDVAR names a --SEQ variable";
        assertSame(written, message(rule, relrec, "RELREC", written));
    }


    @Test
    void anApDatasetResolvesWithItsSuffix() throws IOException
    {
        Rule rule = rule("var_exists(\"--SEQ\")");
        IDataTable apmh = MockTable.of().name("APMH").col("DOMAIN", "APMH").col("APID", "A1")
                .col("MHSEQ", "1").build();
        assertEquals("MHSEQ must be present", message(rule, apmh, "APMH", "--SEQ must be present"));
    }


    @Test
    void aKeyVariableTemplateOfAnotherDatasetStaysAsWritten() throws IOException
    {
        // COREJ-ADAM-0324's shape: key_variable= keeps its template — the candidates resolve
        // against the TARGET dataset at evaluation — so the Check reads no --SEQ here
        Rule rule = rule("not empty(SRCSEQ) and referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID]) == 0");
        IDataTable adae = MockTable.of().name("ADAE").col("USUBJID", "S1").col("SRCDOM", "AE")
                .col("SRCSEQ", "1").build();
        String written = "SRCSEQ must hold the --SEQ or ASEQ value of the source record.";
        assertEquals(written, message(rule, adae, "ADAE", written));
    }


    @Test
    void anUnspecialisedRuleLeavesTheTextLiteral() throws IOException
    {
        Rule rule = rule("--STAT == \"NOT DONE\"");
        String written = "--STAT is NOT DONE";
        assertSame(written, message(rule, lb(), null, written));
        assertTrue(rule.getNameSlotReads().isEmpty(), "the loaded rule itself records nothing");
    }


    @Test
    void onlyAnIdentifierShapedStandaloneTokenIsAToken()
    {
        Map<String, String> reads = Map.of("--STAT", "LBSTAT", "--TESTCD", "LBTESTCD", "--X", "LBX",
                "--ABCDEFGH", "LBABCDEFGH");
        // too short (one character), too long (eight), lower case, glued to a word on either side
        assertEquals("--X --ABCDEFGH --stat AP--STAT --STATS LBSTAT, LBTESTCD.", MessageTokens
                .resolve("--X --ABCDEFGH --stat AP--STAT --STATS --STAT, --TESTCD.", reads));
        assertNull(MessageTokens.resolve(null, reads));
        String untouched = "no token here";
        assertSame(untouched, MessageTokens.resolve(untouched, reads));
    }


    @Test
    void aPublisherRulesMessageKeepsItsSheetRowsTextOnEveryDataset() throws IOException
    {
        // RV-P51T2a MED-1: FDA-SD0002-A reads --OBJ on FA; its sheet row says '--OBJ is not
        // populated.' and the report says exactly that — only the COREJ families resolve
        IDataTable fa = MockTable.of().name("FA").col("DOMAIN", "FA").col("FAOBJ", "").build();
        String written = "--OBJ is not populated.";
        for (String publisher : new String[]
        {
                "FDA-SD0002-A", "CDISC-CG0088", "PMDA-SD0002-A"
        })
        {
            assertSame(written, message(rule(publisher, "empty(--OBJ)"), fa, "FA", written),
                    publisher);
        }
        assertEquals("FAOBJ is not populated.",
                message(rule("COREJ-SDTM-0001", "empty(--OBJ)"), fa, "FA", written),
                "a COREJ rule with the same Check names what it read");
        assertTrue(MessageTokens.resolvesTokens("COREJ-SEND-0908"));
        assertFalse(MessageTokens.resolvesTokens("CDISC-COREJ-1"));
        assertFalse(MessageTokens.resolvesTokens(null));
    }


    @Test
    void aTripleHyphenIsNoToken()
    {
        // RV-P51T2a NIT: the P0-B classifier excludes a '-' before the token; so does the resolver
        assertEquals("a ---STAT rule and LBSTAT",
                MessageTokens.resolve("a ---STAT rule and --STAT", Map.of("--STAT", "LBSTAT")));
    }


    @Test
    void aReportedMessageIsMatchedToTheTemplateItResolvedFrom()
    {
        // RV-P51T2a MED-2: the Issue_Summary groups a bundled expansion under its declared text
        String template = "--PRESP is not present when --OCCUR is, see \"--X\"";
        assertTrue(MessageTokens.resolvesTo(template, template), "unresolved");
        assertTrue(MessageTokens.resolvesTo(template,
                "CMPRESP is not present when CMOCCUR is, see \"--X\""));
        assertTrue(
                MessageTokens.resolvesTo(template,
                        "MHPRESP is not present when --OCCUR is, see \"--X\""),
                "one token resolved");
        assertFalse(
                MessageTokens.resolvesTo(template,
                        "CMPRESP is not present when CMOCCUR is, see \"CMX\""),
                "a quoted span is kept");
        assertFalse(
                MessageTokens.resolvesTo(template,
                        "CMPRESX is not present when CMOCCUR is, see \"--X\""),
                "the tail must match");
        assertFalse(
                MessageTokens.resolvesTo(template,
                        "PRESP is not present when CMOCCUR is, see \"--X\""),
                "a name longer than the tail");
        assertFalse(
                MessageTokens.resolvesTo(template,
                        "CMPRESP is not present when CMOCCUR is, see \"--X\" too"),
                "nothing after");
        assertFalse(MessageTokens.resolvesTo("--STAT is set", "LBSTATX is set"),
                "the name stands alone");
        assertFalse(MessageTokens.resolvesTo("a --STAT", "b LBSTAT"));
    }
}
