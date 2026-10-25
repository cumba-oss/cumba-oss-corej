package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.metadata.AdamDataStructureDetector;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.testkit.LoggerCapture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The loader's diagnostic texts and log lines (Pack CJ-2 W4, the LOG / MSG survivors of
 * {@link RulePackageLoader}). A load error and a load warning are contract, asserted as exact text
 * on both sides of every message ternary; a log line is asserted by its level and its arguments,
 * the wording being incidental.
 */
class RulePackageLoaderMessageTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ID = "T-MSG";

    private static final String NEUTRAL = "AESEV == \"x\"";

    /** A rule body with the id, the given Check and members, and a default Outcome. */
    private static Map<String, Object> body(String check, Object... members)
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", ID));
        rule.put("Check", Map.of("expression", check));
        for (int i = 0; i < members.length; i += 2)
        {
            rule.put((String) members[i], members[i + 1]);
        }
        rule.putIfAbsent("Outcome", Map.of("Message", "m"));
        return rule;
    }


    private static String pkg(Map<String, Object> rules) throws IOException
    {
        return JSON.writeValueAsString(Map.of("rules", rules));
    }


    private static Rule load(Map<String, Object> body) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(pkg(Map.of("x", body))).getRules().get("x");
        assertNotNull(rule);
        return rule;
    }

    /** What a load writes to the loader's logger, at every level. */
    private record Logged(RulePackage pkg, List<LogRecord> records)
    {

        /** The records whose raw message is exactly {@code message}. */
        List<LogRecord> withMessage(String message)
        {
            return records.stream().filter(r -> message.equals(r.getMessage())).toList();
        }
    }

    private static Logged logged(String json) throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(RulePackageLoader.class.getName()))
        {
            RulePackage pkg = RulePackageLoader.loadFromString(json);
            return new Logged(pkg, log.records());
        }
    }


    private static Logged logged(Map<String, Object> body) throws IOException
    {
        return logged(pkg(Map.of("x", body)));
    }


    private static LogRecord sole(List<LogRecord> records)
    {
        assertEquals(1, records.size(), records::toString);
        return records.getFirst();
    }

    // -----------------------------------------------------------------------
    // removeParkedRules: the WARNING summary in the plural
    // -----------------------------------------------------------------------


    /** Two parked rules are summarised once, in the plural, sorted by id. */
    @Test
    void twoParkedRulesAreSummarisedInThePlural() throws IOException
    {
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("b",
                body(NEUTRAL, "Core", Map.of("Id", "X-2"), "Executability", "Not Executable"));
        rules.put("a",
                body(NEUTRAL, "Core", Map.of("Id", "X-1"), "Executability", "Not Executable"));
        Logged logged = logged(pkg(rules));
        assertEquals(Map.of(), logged.pkg().getRules());
        List<LogRecord> warnings = logged.records().stream()
                .filter(r -> r.getLevel() == Level.WARNING).toList();
        assertArrayEquals(new Object[]
        {
                "[parked] 2 rules declaring Executability: \"Not Executable\" were not loaded and"
                        + " will not run: X-1, X-2 (enable DEBUG on "
                        + RulePackageLoader.class.getName() + " for each rule's ExecutabilityHint)"
        }, sole(warnings).getParameters());
    }

    // -----------------------------------------------------------------------
    // injectInlineOperationGates: the INFO line naming the injected gate
    // -----------------------------------------------------------------------


    @Test
    void anInjectedGateIsNamedAtInfo() throws IOException
    {
        Logged logged = logged(body("domain_is_custom() == false"));
        LogRecord info = sole(logged.withMessage("[{0}] injected availability gate into"
                + " Precondition: {1} (an inlined library/define/dictionary operation without it"
                + " silently PASSes instead of SKIPPING when the provider is absent)"));
        assertEquals(Level.INFO, info.getLevel());
        assertArrayEquals(new Object[]
        {
                ID, "library_available() and available(domain_is_custom())"
        }, info.getParameters());
    }

    // -----------------------------------------------------------------------
    // reportMixedPatternShapes: an invalid regex is left to the pattern gate, at DEBUG
    // -----------------------------------------------------------------------


    @Test
    void anInvalidAllOrNoneRegexIsLeftToThePatternGate() throws IOException
    {
        Logged logged = logged(body(NEUTRAL, "Requirements",
                Map.of("Variables", Map.of("All_Or_None", List.of(List.of("/(/", "AESEV"))))));
        // the pattern gate's own refusal (its tail is the JDK's PatternSyntaxException text)
        String error = logged.pkg().getRules().get("x").getLoadError();
        assertNotNull(error);
        assertTrue(error.startsWith("[" + ID + "] Requirements.Variables.All_Or_None entry '/(/'"
                + " is not a valid pattern: "), error);
        LogRecord debug = sole(logged.withMessage("invalid regex left to the pattern gate: {0}"));
        assertEquals(Level.FINE, debug.getLevel(), "System.Logger DEBUG is JUL FINE");
        assertEquals("/(/", String.valueOf(debug.getParameters()[0]));
    }

    // -----------------------------------------------------------------------
    // validateEnumFields / checkDomainWildcardPrefixList: the load warning and its WARNING line
    // -----------------------------------------------------------------------


    @Test
    void aTwoCharacterWildcardPrefixIsALoadWarningLoggedAtWarning() throws IOException
    {
        String warning = "[" + ID + "] Scope.Domains.Include entry 'AE--' has a 2-character"
                + " wildcard prefix, which reads as an SDTM domain code. A `--` token matches a"
                + " name of exactly 4 characters, so it misses every split form of AE (whose"
                + " data-derived base is the 2-character 'AE' itself) — a silent false negative."
                + " Scope the plain domain code instead: 'AE'.";
        Logged logged = logged(
                body(NEUTRAL, "Scope", Map.of("Domains", Map.of("Include", List.of("AE--")))));
        Rule rule = logged.pkg().getRules().get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(warning, rule.getLoadWarning());
        List<LogRecord> warnings = logged.records().stream()
                .filter(r -> r.getLevel() == Level.WARNING).toList();
        assertArrayEquals(new Object[]
        {
                warning
        }, sole(warnings).getParameters());
        // the control: a clean rule logs no WARNING
        assertEquals(List.of(), logged(body(NEUTRAL)).records().stream()
                .filter(r -> r.getLevel() == Level.WARNING).toList());
    }

    // -----------------------------------------------------------------------
    // checkMatchDatasetRequirements: the R7 gap, on its own channel and at DEBUG
    // -----------------------------------------------------------------------


    @Test
    void anUndeclaredSecondaryIsTheGapWarningAndADebugLine() throws IOException
    {
        String gap = "[" + ID + "] Match_Datasets [DM] not declared in Requirements.Datasets: a"
                + " secondary that does not resolve is a silent no-join, and the rule then"
                + " evaluates on a changed meaning";
        Map<String, Object> joined = body("AESEV == DM.ARM", "Sensitivity", "Record",
                "Match_Datasets", List.of(Map.of("Name", "DM", "Keys", List.of("USUBJID"))));
        Logged logged = logged(KeyedJoinFixtures.declared(pkg(Map.of("x", joined))));
        Rule rule = logged.pkg().getRules().get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(gap, rule.getRequirementsGapWarning());
        LogRecord debug = sole(logged
                .records().stream().filter(r -> r.getParameters() != null
                        && r.getParameters().length == 1 && gap.equals(r.getParameters()[0]))
                .toList());
        assertEquals(Level.FINE, debug.getLevel());
    }

    // -----------------------------------------------------------------------
    // validateOutputVariableDriverTemplates: singular and plural
    // -----------------------------------------------------------------------


    private static @Nullable String driverError(String... outputVariables) throws IOException
    {
        return load(body("not empty(APHASEN)", "Outcome",
                Map.of("Message", "m", "Output_Variables", List.of(outputVariables))))
                        .getLoadError();
    }


    @Test
    void aDriverTemplateInOutputVariablesIsNamedInTheSingularAndThePlural() throws IOException
    {
        String tail = " a ${…} driver, which is resolved per row and cannot name a report column;"
                + " list the concrete columns";
        assertEquals("[" + ID + "] Outcome.Output_Variables: PH${APHASEN:%d}SDT carries" + tail,
                driverError("APHASEN", "PH${APHASEN:%d}SDT"));
        assertEquals(
                "[" + ID + "] Outcome.Output_Variables: PH${APHASEN:%d}SDT,"
                        + " PH${APHASEN:%d}EDT carry" + tail,
                driverError("PH${APHASEN:%d}SDT", "PH${APHASEN:%d}EDT"));
    }

    // -----------------------------------------------------------------------
    // checkTokenList: ALL is offered in an Include list only
    // -----------------------------------------------------------------------


    @Test
    void anUnknownScopeTokenOffersAllInAnIncludeListOnly() throws IOException
    {
        String known = new TreeSet<>(AdamDataStructureDetector.STRUCTURE_TOKENS).toString();
        String error = load(body(NEUTRAL, "Scope",
                Map.of("Data_Structures",
                        Map.of("Include", List.of("BOGUS"), "Exclude", List.of("BOGUS")))))
                                .getLoadError();
        assertNotNull(error);
        assertEquals(List.of(
                "[" + ID + "] Scope.Data_Structures.Include entry 'BOGUS' is not an exact known"
                        + " token (known: " + known + ", ALL)",
                "[" + ID + "] Scope.Data_Structures.Exclude entry 'BOGUS' is not an exact known"
                        + " token (known: " + known + ")"),
                List.of(error.split("; ")));
    }

    // -----------------------------------------------------------------------
    // validateSubstitutionOperand: an operand outside any comparison names no operator
    // -----------------------------------------------------------------------


    /**
     * Under an arithmetic operator the operand sits under no comparison: the refusal names its
     * position and no operator — in the parse-error form and in the mismatch form.
     */
    @Test
    void anOperandUnderArithmeticNamesItsPositionAndNoOperator() throws IOException
    {
        String adjacent = "adjacent `${*}` placeholders in operand `PH${*}${*}SDT` are not allowed"
                + " (ambiguous digit split)";
        assertEquals("[" + ID + "] Check parse error: name=`PH${*}${*}SDT`: " + adjacent,
                load(body("PH${*}${*}SDT + 1 == 2")).getLoadError());
        assertEquals("[" + ID + "] Check parse error: value=`PH${*}${*}SDT`: " + adjacent,
                load(body("1 + PH${*}${*}SDT == 2")).getLoadError());
        assertEquals("[" + ID + "] Check operator mismatch: value=`PH${*}SDT`: operator `null` is"
                + " not allowed for `${*}` in value position; only list-aware operators"
                + " (is_contained_by, is_not_contained_by, is_contained_by_case_insensitive,"
                + " is_not_contained_by_case_insensitive) accept a wildcard list",
                load(body("1 + PH${*}SDT == 2")).getLoadError());
        assertEquals(
                "[" + ID + "] Check operator mismatch: name=`PH${*}SDT`: operator `null` is"
                        + " not allowed for `${*}` in name position; only `exists` / `not_exists` /"
                        + " `var_exists` / `var_not_exists` are list-aware in this position",
                load(body("PH${*}SDT + 1 == 2")).getLoadError());
    }

    // -----------------------------------------------------------------------
    // validateReportedBindingTypes: an authored entry is removed, a derived one excluded
    // -----------------------------------------------------------------------


    @Test
    void aReportedListOfBooleansIsRemovedWhenAuthoredAndExcludedWhenDerived() throws IOException
    {
        String hint = "$b holds a list<boolean> (one answer per element), which is read only by a"
                + " quantifier: any($b), all($b) or none($b) — report the columns it reads"
                + " instead, and ";
        List<Map<String, String>> bindings = List.of(
                Map.of("name", "$b", "expression", "is_valid_date(values([AESTDTC, AEENDTC]))"));
        Rule authored = load(body("any($b)", "Sensitivity", "Record", "Bindings", bindings,
                "Outcome", Map.of("Message", "m", "Output_Variables", List.of("AESTDTC", "$b"))));
        assertEquals("[" + ID + "] Outcome.Output_Variables: $b is reported, but " + hint
                + "remove $b from Output_Variables", authored.getLoadError());
        // not authored: the effective list the derivation would hand the gate
        Rule derived = load(body("any($b)", "Sensitivity", "Record", "Bindings", bindings,
                "Outcome", Map.of("Message", "m", "Output_Variables", List.of("AESTDTC"))));
        assertNull(derived.getLoadError(), derived.getLoadError());
        RulePackageLoader.validateReportedBindingTypes(derived, List.of("AESTDTC", "$b"));
        assertEquals("[" + ID + "] Outcome.Output_Variables: $b is reported, but " + hint
                + "exclude it with !$b", derived.getLoadError());
    }

    // -----------------------------------------------------------------------
    // checkJoinTypeOnLeftOnlyEntry: why a Join_Type has no effect
    // -----------------------------------------------------------------------


    @Test
    void anIneffectiveJoinTypeNamesWhyNoJoinIsBuilt() throws IOException
    {
        assertEquals("[" + ID + "] Join_Type 'left' on Match_Datasets entry without a Name has no"
                + " effect — the entry has no Name, so no keyed part is built for it and nothing"
                + " reads its Join_Type; remove it",
                load(body(NEUTRAL, "Sensitivity", "Record", "Match_Datasets",
                        List.of(Map.of("Join_Type", "left")))).getLoadError());
        assertEquals("[" + ID + "] Join_Type 'left' on Match_Datasets entry 'DM' has no effect —"
                + " the entry declares no Keys and is neither Child nor a forward RELREC entry, so"
                + " no join is built for it and nothing reads its Join_Type; remove it",
                load(body(NEUTRAL, "Sensitivity", "Record", "Match_Datasets",
                        List.of(Map.of("Name", "DM", "Join_Type", "left")))).getLoadError());
    }

    // -----------------------------------------------------------------------
    // checkSuppKeys: the qualified side is the one named
    // -----------------------------------------------------------------------


    private static @Nullable String suppKeysError(String left, String right) throws IOException
    {
        return load(body(NEUTRAL, "Sensitivity", "Record", "Supp_Keys",
                List.of(Map.of("left", left, "right", right)))).getLoadError();
    }


    /**
     * A qualified right side is named when the left side is plain; a dot at the very start of the
     * left side is the dot-ended-name load error (CJ-2 C128: no column name may start with a dot),
     * never "the qualified column".
     */
    @Test
    void aQualifiedSuppKeyNamesTheQualifiedSide() throws IOException
    {
        String tail = "': the key reads the evaluated dataset (left) and its SUPP dataset (right)"
                + " only — write the column unqualified";
        assertEquals("[" + ID + "] Supp_Keys names the qualified column 'SUPPAE.USUBJID" + tail,
                suppKeysError("USUBJID", "SUPPAE.USUBJID"));
        assertEquals("[" + ID + "] Supp_Keys names the column '.USUBJID', which starts with a dot"
                + " — no column name may start or end with '.' (a qualified name is"
                + " DATASET.VARIABLE)", suppKeysError(".USUBJID", "USUBJID"));
    }

    // -----------------------------------------------------------------------
    // presentKeys: an accessor that cannot be read is no present key, and says why at DEBUG
    // -----------------------------------------------------------------------

    /** A bound block one of whose getters fails. */
    public static final class HalfReadable
    {

        public String getReadable()
        {
            return "r";
        }

        /** Whether the broken getter fails; always, in this test. */
        private static final boolean BROKEN = true;

        public String getBroken()
        {
            if (BROKEN)
            {
                throw new IllegalStateException("unreadable");
            }
            return "b";
        }
    }

    @Test
    void anUnreadableAccessorIsNoPresentKeyAndIsTracedAtDebug()
    {
        java.util.Set<String> present;
        List<LogRecord> records;
        try (LoggerCapture log = LoggerCapture.attach(RulePackageLoader.class.getName()))
        {
            present = RulePackageLoader.presentKeys(new HalfReadable());
            records = log.records();
        }
        assertEquals(java.util.Set.of("readable"), present);
        LogRecord debug = sole(records);
        assertEquals(Level.FINE, debug.getLevel());
        assertEquals("presentKeys: {0}", debug.getMessage());
        String failure = String.valueOf(debug.getParameters()[0]);
        assertTrue(failure.startsWith(IllegalArgumentException.class.getName()), failure);
        assertTrue(failure.contains("unreadable"), failure);
    }

    // -----------------------------------------------------------------------
    // checkVariableUniverse: the define-item-only notice needs the Data universe AND the cursor
    // -----------------------------------------------------------------------


    private static List<LogRecord> defineNotices(Map<String, Object> body) throws IOException
    {
        Logged logged = logged(body);
        Rule rule = logged.pkg().getRules().get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return logged.records().stream()
                .filter(r -> r.getMessage() != null
                        && r.getMessage().contains("reads the define-item-only attribute"))
                .toList();
    }


    /**
     * The notice is for a cursor read under the Data universe: the Define universe iterates the
     * ItemDefs (nothing to say), and a read that names its variable runs no cursor at all.
     */
    @Test
    void theDefineItemOnlyNoticeNeedsTheDataUniverseAndTheCursor() throws IOException
    {
        String cursor = "var_ccode(\"DEFINE\") == \"C1\"";
        LogRecord notice = sole(defineNotices(body(cursor)));
        assertEquals(Level.INFO, notice.getLevel());
        assertArrayEquals(new Object[]
        {
                ID, "var_ccode"
        }, notice.getParameters());
        assertEquals(List.of(), defineNotices(body(cursor, "Variable_Universe", "Define")));
        assertEquals(List.of(), defineNotices(body("var_ccode(\"AETERM\", \"DEFINE\") == \"C1\"")));
    }
}
