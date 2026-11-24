package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-corej-rule-per-domain-copies} Part B, phase B1, end to end through
 * {@link StudyValidationService#validate} — the one entry the CLI, REST, the data browser and the
 * remote backend share — on a synthetic corpus: a survivor {@code COREJ-X-0001} ({@code --REASND}
 * populated, BW and CL), the id {@code COREJ-X-0002} merged into it (formerly CL), and an unrelated
 * DM rule. The study: BW and CL with one populated {@code --REASND} each, a two-subject DM.
 * <ul>
 * <li>selection through the map (R4, MD-6 / MD-7 / MD-19): {@code -er <old>} excludes the survivor
 * in EVERY dataset, {@code -r <old>} runs it everywhere, a named survivor announces its widened
 * reach;</li>
 * <li>MD-8 (owner 2026-11-24): every id the run did not load and the map does not take to a loaded
 * survivor — unknown, of another package of the corpus, merged into a rule of another package —
 * selects nothing and is named in ONE WARNING per list; a stale manifest {@code ruleIndex} key
 * changes nothing;</li>
 * <li>the load: a malformed, cyclic or disagreeing map fails the run;</li>
 * <li>MD-22: a run selecting two packages that carry one id reports it once;</li>
 * <li>MD-12 wiring: the finding's message names what the specialised Check read.</li>
 * </ul>
 */
class RuleIdMapRunTest
{

    private static final List<String> CUSTOM_PRODUCT = List.of("standards/custom/1-0");

    private static final String LOGGER_NAME = StudyValidationService.class.getName();

    private static final String SURVIVOR = "COREJ-X-0001";

    private static final String MERGED = "COREJ-X-0002";

    private static final String DM_RULE = "COREJ-X-0003";

    private static final String OTHER_PACKAGE_ID = "COREJ-Y-0009";

    private static final String MAIN = "rules-corej-custom-1-0.json";

    private static final String OTHER = "rules-corej-other-1-0.json";

    private static final String MAP_ROW = """
            "%s": {"survivor": "%s", "class": "UNION", "scope": {"Domains": {"Include": ["CL"]}}}"""
            .formatted(MERGED, SURVIVOR);

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // Fixture
    // ------------------------------------------------------------------

    private static String reasndRule(String aId, String aDomains)
    {
        return """
                "%s": {"Core": {"Id": "%s"}, "Scope": {"Domains": {"Include": [%s]}},
                  "Check": {"expression": "not empty(--REASND)"},
                  "Outcome": {"Message": "--REASND is populated; --STAT must be NOT DONE"}}"""
                .formatted(aId, aId, aDomains);
    }


    private static String dmRule(String aId, String aCheck)
    {
        return """
                "%s": {"Core": {"Id": "%s"}, "Scope": {"Domains": {"Include": ["DM"]}},
                  "Check": {"expression": "%s"}, "Outcome": {"Message": "%s fired"}}"""
                .formatted(aId, aId, aCheck, aId);
    }


    private static String pkg(@Nullable String aMap, String... aRules)
    {
        return "{\"rules\": {" + String.join(",\n", aRules) + "}"
                + (aMap == null ? "" : ", \"ruleIdMap\": {" + aMap + "}") + "}";
    }


    /** The standard corpus: the main package (survivor + DM rule + the map) and another package. */
    private Path corpus(@Nullable String aPackageMap, @Nullable String aManifestMap,
            boolean aRuleIndex)
        throws IOException
    {
        return corpusOf(
                Map.of(MAIN,
                        pkg(aPackageMap, reasndRule(SURVIVOR, "\"BW\", \"CL\""),
                                dmRule(DM_RULE, "not empty(USUBJID)")),
                        OTHER, pkg(null, dmRule(OTHER_PACKAGE_ID, "not empty(USUBJID)"))),
                aManifestMap, aRuleIndex);
    }


    private Path corpusOf(Map<String, String> aPackages, @Nullable String aManifestMap,
            boolean aRuleIndex)
        throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules-" + System.nanoTime()));
        List<RulePackageManifest.Entry> entries = new java.util.ArrayList<>();
        for (Map.Entry<String, String> p : new java.util.TreeMap<>(aPackages).entrySet())
        {
            Files.writeString(dir.resolve(p.getKey()), p.getValue());
            String standard = p.getKey().substring("rules-corej-".length(),
                    p.getKey().length() - "-1-0.json".length());
            entries.add(new RulePackageManifest.Entry(p.getKey(), "COREJ", standard, "1-0", 1,
                    List.of()));
        }
        new RulePackageManifest("test", entries).writeTo(dir);
        if (aManifestMap != null || aRuleIndex)
        {
            // the generated keys, written as the corpus would: beside the entries
            String manifest = Files.readString(dir.resolve(RulePackageManifest.FILE_NAME)).trim();
            StringBuilder extra = new StringBuilder();
            if (aManifestMap != null)
            {
                extra.append(", \"ruleIdMap\": {").append(aManifestMap).append('}');
            }
            if (aRuleIndex)
            {
                extra.append(", \"ruleIndex\": {\"").append(SURVIVOR).append("\": [\"").append(MAIN)
                        .append("\"], \"").append(DM_RULE).append("\": [\"").append(MAIN)
                        .append("\"], \"").append(OTHER_PACKAGE_ID).append("\": [\"").append(OTHER)
                        .append("\"]}");
            }
            Files.writeString(dir.resolve(RulePackageManifest.FILE_NAME),
                    manifest.substring(0, manifest.length() - 1) + extra + "}\n");
        }
        return dir;
    }


    private StudyValidationParams.Builder params(Path aRules, String... aPackages)
    {
        return StudyValidationParams.builder().manager(Study.manager())
                .dataLibrary(tempDir.toString()).rulesDir(aRules.toString())
                .rulesPackages(List.of(aPackages.length == 0 ? new String[]
                {
                        "corej-custom-1-0"
                } : aPackages)).metadataProducts(CUSTOM_PRODUCT);
    }


    private static StudyValidationResult run(LoggerCapture aLog, StudyValidationParams aParams)
        throws IOException
    {
        aLog.clear();
        return new StudyValidationService("0.0.0-test").validate(aParams);
    }


    private static long findings(StudyValidationResult aResult, String aId, String aDataset)
    {
        return aResult.sections().issueDetails().stream()
                .filter(row -> aId.equals(row.get("core_id")) && String.valueOf(row.get("dataset"))
                        .toUpperCase(java.util.Locale.ROOT).startsWith(aDataset))
                .count();
    }


    private static long rulesReportRows(StudyValidationResult aResult, String aId)
    {
        return aResult.rulesReport().stream().filter(row -> aId.equals(row.get("core_id"))).count();
    }


    private static List<String> messages(LoggerCapture aLog, Level aLevel, String aFragment)
    {
        return aLog.records().stream()
                .filter(r -> r.getLevel().equals(aLevel) && r.getMessage() != null)
                .map(r -> java.text.MessageFormat.format(r.getMessage(), r.getParameters()))
                .filter(m -> m.contains(aFragment)).toList();
    }

    // ------------------------------------------------------------------
    // Selection through the map
    // ------------------------------------------------------------------


    @Test
    void excludingAMergedIdExcludesTheSurvivorInEveryDataset() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).excludeRules(List.of(MERGED)).build());

            assertEquals(0, findings(result, SURVIVOR, "BW"), "excluded on BW, which " + MERGED
                    + " never covered (MD-7: disabled by id for ALL domains)");
            assertEquals(0, findings(result, SURVIVOR, "CL"));
            assertEquals(0, rulesReportRows(result, SURVIVOR), "the survivor did not run at all");
            assertEquals(2, findings(result, DM_RULE, "DM"), "the other rule still runs");
            assertEquals(1,
                    messages(log, Level.INFO, "Rule " + MERGED + " was merged into " + SURVIVOR
                            + "; excluding " + SURVIVOR).size(),
                    () -> String.valueOf(log.messages()));
            assertEquals(1, messages(log, Level.INFO,
                    "Rule " + SURVIVOR + " also covers what the rule(s) merged into it covered: "
                            + MERGED + " (Domains CL)").size(),
                    () -> String.valueOf(log.messages()));
            assertTrue(messages(log, Level.WARNING, MERGED).isEmpty(), "a mapped id never warns");
        }
    }


    @Test
    void includingAMergedIdRunsTheSurvivorInEveryDataset() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).includeRules(List.of(MERGED)).build());

            assertEquals(1, findings(result, SURVIVOR, "BW"));
            assertEquals(1, findings(result, SURVIVOR, "CL"));
            assertEquals(0, findings(result, DM_RULE, "DM"), "only the selection runs");
            assertEquals(1, messages(log, Level.INFO,
                    "Rule " + MERGED + " was merged into " + SURVIVOR + "; selecting " + SURVIVOR)
                            .size());
        }
    }


    @Test
    void namingTheSurvivorAnnouncesItsWidenedReach() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, params(rules).excludeRules(List.of(SURVIVOR)).build());

            assertEquals(List.of(
                    "Rule " + SURVIVOR + " also covers what the rule(s) merged into it covered: "
                            + MERGED + " (Domains CL)"),
                    messages(log, Level.INFO, "also covers"));
            assertTrue(messages(log, Level.INFO, "was merged into").isEmpty(),
                    "the survivor is named, nothing is mapped");
        }
    }


    /** MD-8's one WARNING for a list: {@code n} ids, sorted, the verb agreeing with {@code n}. */
    private static String notSelected(String aList, String... aIds)
    {
        return aIds.length + (aIds.length == 1 ? " rule id" : " rule ids") + " in the run's rule "
                + aList + " list " + (aIds.length == 1 ? "is" : "are")
                + " not in the selected packages and " + (aIds.length == 1 ? "selects" : "select")
                + " nothing: " + String.join(", ", aIds);
    }


    @Test
    void anIdOfAnotherPackageOfTheCorpusWarns() throws IOException
    {
        // owner 2026-11-24 (MD-8): an id given but in none of the selected packages ALWAYS warns —
        // an id of another package of the corpus included; a stale manifest `ruleIndex` key (a
        // package built before the key was dropped) changes nothing
        for (boolean ruleIndex : new boolean[]
        {
                true, false
        })
        {
            Path rules = corpus(MAP_ROW, MAP_ROW, ruleIndex);
            try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
            {
                StudyValidationResult result = run(log,
                        params(rules).excludeRules(List.of(OTHER_PACKAGE_ID)).build());

                assertEquals(List.of(notSelected("exclude", OTHER_PACKAGE_ID)),
                        messages(log, Level.WARNING, "selected packages"),
                        "ruleIndex " + ruleIndex);
                assertEquals(2, findings(result, DM_RULE, "DM"), "nothing of the run excluded");
            }
        }
    }


    @Test
    void theIdsNotInTheSelectedPackagesAreOneWarningPerListNamingAll() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules)
                    .includeRules(List.of("COREJ-NOPE-B", DM_RULE, "COREJ-NOPE-A", "COREJ-NOPE-B"))
                    .excludeRules(List.of(OTHER_PACKAGE_ID, "COREJ-NOPE-C")).build());

            assertEquals(
                    List.of(notSelected("include", "COREJ-NOPE-A", "COREJ-NOPE-B"),
                            notSelected("exclude", "COREJ-NOPE-C", OTHER_PACKAGE_ID)),
                    messages(log, Level.WARNING, "selected packages"),
                    () -> String.valueOf(log.messages()));
            assertEquals(2, messages(log, Level.WARNING, "COREJ-NOPE").size(),
                    "no id is warned on its own");
            assertEquals(2, findings(result, DM_RULE, "DM"), "the loaded id is selected as named");
        }
    }


    @Test
    void theResultCarriesEachListsWarningAsLogged() throws IOException
    {
        // owner 2026-11-24 MD8-UI (b): the warning reaches the run's notes in the data browser,
        // which reads it from the result - the same lines, once per list, include first
        Path rules = corpus(MAP_ROW, MAP_ROW, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult both = run(log, params(rules)
                    .includeRules(List.of("COREJ-NOPE-B", DM_RULE, "COREJ-NOPE-A", "COREJ-NOPE-B"))
                    .excludeRules(List.of(OTHER_PACKAGE_ID, "COREJ-NOPE-C")).build());
            assertEquals(
                    List.of(notSelected("include", "COREJ-NOPE-A", "COREJ-NOPE-B"),
                            notSelected("exclude", "COREJ-NOPE-C", OTHER_PACKAGE_ID)),
                    both.selectionWarnings());
            assertEquals(messages(log, Level.WARNING, "selected packages"),
                    both.selectionWarnings(), "the result's lines are the logged lines");

            StudyValidationResult one = run(log,
                    params(rules).excludeRules(List.of(MERGED, "COREJ-NOPE")).build());
            assertEquals(List.of(notSelected("exclude", "COREJ-NOPE")), one.selectionWarnings(),
                    "a mapped id is no warning; one list, one line");
        }
    }


    @Test
    void aSelectionWithoutAnUnknownIdCarriesNoWarning() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            assertEquals(List.of(), run(log, params(rules).excludeRules(List.of(MERGED)).build())
                    .selectionWarnings(), "a mapped id");
            assertEquals(List.of(),
                    run(log, params(rules).includeRules(List.of(DM_RULE, MERGED)).build())
                            .selectionWarnings(),
                    "a loaded id and a mapped id");
            assertEquals(List.of(), run(log, params(rules).build()).selectionWarnings(),
                    "no selection list");
        }
    }


    @Test
    void anIncludeListOfOnlyIdsTheRunDoesNotLoadAbortsNamingThem() throws IOException
    {
        // CL-MD8UI M1 (owner 2026-11-24 MD8-UI: "always raises a warning"): the include list
        // resolves to nothing, the run aborts and has no result to carry the MD-8 line - the
        // abort's
        // message carries it, as logged, so the data browser's error names the ids
        Path rules = corpus(MAP_ROW, MAP_ROW, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationException unknown = assertThrows(StudyValidationException.class,
                    () -> run(log, params(rules)
                            .includeRules(List.of("COREJ-NOPE-B", "COREJ-NOPE-A")).build()));
            assertEquals(
                    "no rules selected for validation. "
                            + notSelected("include", "COREJ-NOPE-A", "COREJ-NOPE-B"),
                    unknown.getMessage());
            assertEquals(List.of(notSelected("include", "COREJ-NOPE-A", "COREJ-NOPE-B")),
                    messages(log, Level.WARNING, "selected packages"),
                    "the message's line is logged");

            StudyValidationException bothLists = assertThrows(StudyValidationException.class,
                    () -> run(log, params(rules).includeRules(List.of(OTHER_PACKAGE_ID))
                            .excludeRules(List.of("COREJ-NOPE-C")).build()));
            assertEquals(
                    "no rules selected for validation. " + notSelected("include", OTHER_PACKAGE_ID)
                            + "; " + notSelected("exclude", "COREJ-NOPE-C"),
                    bothLists.getMessage(),
                    "another package's id; each list's line, include first");

            StudyValidationException noUnknownId = assertThrows(StudyValidationException.class,
                    () -> run(log, params(rules).includeRules(List.of(DM_RULE))
                            .excludeRules(List.of(DM_RULE)).build()));
            assertEquals("no rules selected for validation.", noUnknownId.getMessage(),
                    "every named id loaded: the bare sentence");
        }
    }


    @Test
    void anIncludedIdMergedIntoARuleTheRunDoesNotLoadAbortsNamingIt() throws IOException
    {
        // the plan's 10.3 example: a remembered removed id whose survivor this run does not load
        // (COREJ-SEND-0938 on an SDTM run) is the whole include list
        String map = """
                "%s": {"survivor": "COREJ-Z-0001", "class": "UNION", "scope": {"Domains": {"Include": ["CL"]}}}"""
                .formatted(MERGED);
        Path rules = corpus(map, map, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationException e = assertThrows(StudyValidationException.class,
                    () -> run(log, params(rules).includeRules(List.of(MERGED)).build()));
            assertEquals("no rules selected for validation. " + notSelected("include", MERGED),
                    e.getMessage());
        }
    }


    @Test
    void aMappedIdInformsAndOnlyTheUnknownIdWarns() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            run(log, params(rules).excludeRules(List.of(MERGED, "COREJ-NOPE")).build());

            assertEquals(1,
                    messages(log, Level.INFO, "Rule " + MERGED + " was merged into " + SURVIVOR
                            + "; excluding " + SURVIVOR).size(),
                    () -> String.valueOf(log.messages()));
            assertEquals(List.of(notSelected("exclude", "COREJ-NOPE")),
                    messages(log, Level.WARNING, "selected packages"));
            assertEquals(List.of(), messages(log, Level.WARNING, MERGED),
                    "a mapped id never warns");
        }
    }


    @Test
    void anIdOfTheRunsOwnRulesFileDoesNotWarn() throws IOException
    {
        // the universe is what the run loaded: a sponsor --rules-file beside the packages
        Path rules = corpus(null, null, false);
        Path sponsor = Files.writeString(tempDir.resolve("sponsor-rules.json"),
                pkg(null, dmRule("SPONSOR-0001", "not empty(USUBJID)")));
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).rulesFiles(List.of(sponsor.toString()))
                            .excludeRules(List.of("SPONSOR-0001", "COREJ-NOPE")).build());

            assertEquals(List.of(notSelected("exclude", "COREJ-NOPE")),
                    messages(log, Level.WARNING, "selected packages"),
                    () -> String.valueOf(log.messages()));
            assertEquals(0, findings(result, "SPONSOR-0001", "DM"), "the sponsor rule excluded");
            assertEquals(2, findings(result, DM_RULE, "DM"));
        }
    }


    @Test
    void anIdMergedIntoARuleTheRunDoesNotLoadWarns() throws IOException
    {
        // a remembered SEND id on an SDTM run: neither it nor its survivor is in the selected
        // packages, so it selects nothing — and, like every such id, warns (owner 2026-11-24,
        // MD-8 "always"; it was quiet at DEBUG while an id of another package was quiet)
        String map = """
                "%s": {"survivor": "COREJ-Z-0001", "class": "UNION", "scope": {"Domains": {"Include": ["CL"]}}}"""
                .formatted(MERGED);
        Path rules = corpus(map, map, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).excludeRules(List.of(MERGED)).build());

            assertEquals(List.of(), messages(log, Level.INFO, "was merged into"));
            assertEquals(List.of(), messages(log, Level.INFO, "also covers"));
            assertEquals(List.of(notSelected("exclude", MERGED)),
                    messages(log, Level.WARNING, "selected packages"));
            assertEquals(1, findings(result, SURVIVOR, "BW"), "nothing excluded");
        }
    }


    @Test
    void anIdTheRunLoadedIsNeverMappedOrWarned() throws IOException
    {
        // no map at all: the pre-merge behaviour, untouched
        Path rules = corpus(null, null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).excludeRules(List.of(DM_RULE)).build());

            assertEquals(0, findings(result, DM_RULE, "DM"));
            assertEquals(1, findings(result, SURVIVOR, "BW"));
            assertTrue(messages(log, Level.WARNING, "selected packages").isEmpty());
            assertTrue(messages(log, Level.INFO, "also covers").isEmpty());
        }
    }

    // ------------------------------------------------------------------
    // The load
    // ------------------------------------------------------------------


    @Test
    void aMalformedRowFailsTheLoad() throws IOException
    {
        String noSurvivor = "\"" + MERGED + "\": {\"class\": \"UNION\","
                + " \"scope\": {\"Domains\": {\"Include\": [\"CL\"]}}}";
        IOException e = assertThrows(IOException.class, () -> new StudyValidationService("t")
                .validate(params(corpus(noSurvivor, null, false)).build()));
        assertTrue(
                e.getMessage()
                        .contains("malformed ruleIdMap row: '" + MERGED + "' names no survivor"),
                e.getMessage());
    }


    @Test
    void aCyclicMapFailsTheRun() throws IOException
    {
        String cycle = """
                "COREJ-X-0007": {"survivor": "COREJ-X-0008", "class": "UNION",
                  "scope": {"Domains": {"Include": ["AE"]}}},
                "COREJ-X-0008": {"survivor": "COREJ-X-0007", "class": "UNION",
                  "scope": {"Domains": {"Include": ["CM"]}}}""";
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> new StudyValidationService("t")
                        .validate(params(corpus(cycle, cycle, false)).build()));
        assertTrue(e.getMessage().contains("a cycle"), e.getMessage());
    }


    @Test
    void aPackageMapThatDisagreesWithTheManifestFailsTheRun() throws IOException
    {
        String otherSurvivor = MAP_ROW.replace("\"survivor\": \"" + SURVIVOR + "\"",
                "\"survivor\": \"" + DM_RULE + "\"");
        StudyValidationException differs = assertThrows(StudyValidationException.class,
                () -> new StudyValidationService("t")
                        .validate(params(corpus(otherSurvivor, MAP_ROW, false)).build()));
        assertTrue(differs.getMessage().contains("maps " + MERGED + " otherwise than"),
                differs.getMessage());

        String extra = MAP_ROW + ", " + MAP_ROW.replace(MERGED, "COREJ-X-0005");
        StudyValidationException absent = assertThrows(StudyValidationException.class,
                () -> new StudyValidationService("t")
                        .validate(params(corpus(extra, MAP_ROW, false)).build()));
        assertTrue(
                absent.getMessage().contains(
                        "maps COREJ-X-0005, which the ruleIdMap of" + " packages.json does not"),
                absent.getMessage());
    }


    @Test
    void withoutAManifestMapThePackagesUnionIsTheMap() throws IOException
    {
        Path rules = corpus(MAP_ROW, null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log,
                    params(rules).excludeRules(List.of(MERGED)).build());
            assertEquals(0, findings(result, SURVIVOR, "CL"));
            assertEquals(0, findings(result, SURVIVOR, "BW"));
        }
    }

    // ------------------------------------------------------------------
    // MD-22: one rule per Core.Id per run
    // ------------------------------------------------------------------


    @Test
    void anIdTwoSelectedPackagesCarryIsReportedOnce() throws IOException
    {
        // one package per "version": the survivor with a Scope per package, the DM rule identical
        // in both, and an id whose two variants differ in their Check
        Path rules = corpusOf(Map.of(MAIN,
                pkg(null, reasndRule(SURVIVOR, "\"BW\""), dmRule(DM_RULE, "not empty(USUBJID)"),
                        dmRule("COREJ-X-0004", "not empty(USUBJID)")),
                "rules-corej-dart-1-0.json",
                pkg(null, reasndRule(SURVIVOR, "\"CL\""), dmRule(DM_RULE, "not empty(USUBJID)"),
                        dmRule("COREJ-X-0004", "USUBJID != \\\"\\\""))),
                null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME);
                LoggerCapture once = LoggerCapture.attach(OneRulePerId.class.getName()))
        {
            StudyValidationResult result = run(log,
                    params(rules, "corej-custom-1-0", "corej-dart-1-0").build());

            assertEquals(1, findings(result, SURVIVOR, "BW"), "BW from the first package's scope");
            assertEquals(1, findings(result, SURVIVOR, "CL"),
                    "CL from the second package's scope: the union, each dataset once");
            assertEquals(1, rulesReportRows(result, SURVIVOR));
            assertEquals(2, findings(result, DM_RULE, "DM"), "two subjects, each reported once");
            assertEquals(1, rulesReportRows(result, DM_RULE));
            assertEquals(4, findings(result, "COREJ-X-0004", "DM"),
                    "two Checks under one id cannot be one rule: both run, as before");
            assertEquals(1, messages(once, Level.INFO,
                    "2 rule id(s) are carried by more than one selected package; each runs once"
                            + " (1 identical, 1 with a scope per package").size(),
                    () -> String.valueOf(once.messages()));
            assertEquals(1, messages(once, Level.WARNING, "COREJ-X-0004").size());
        }
    }

    // ------------------------------------------------------------------
    // MD-12 wiring
    // ------------------------------------------------------------------


    @Test
    void aFindingsMessageNamesWhatTheSpecialisedCheckRead() throws IOException
    {
        Path rules = corpus(null, null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());
            List<Object> bw = result.sections().issueDetails().stream()
                    .filter(row -> SURVIVOR.equals(row.get("core_id"))
                            && String.valueOf(row.get("dataset")).toUpperCase(java.util.Locale.ROOT)
                                    .startsWith("BW"))
                    .map(row -> row.get("message")).toList();
            assertEquals(List.of("BWREASND is populated; --STAT must be NOT DONE"), bw,
                    "--REASND is read by the Check, --STAT is not");
        }
    }


    @Test
    void aPublisherRulesMessageStaysItsSheetRowsText() throws IOException
    {
        // RV-P51T2a MED-1: MD-12 is the COREJ families' (MD-1); a CDISC / FDA / PMDA rule with
        // the same Check reports its declared message on every dataset
        String publisher = "FDA-X-0001";
        Path rules = corpusOf(Map.of(MAIN, pkg(null, reasndRule(SURVIVOR, "\"BW\", \"CL\""),
                reasndRule(publisher, "\"BW\", \"CL\""))), null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());
            List<Object> published = result.sections().issueDetails().stream()
                    .filter(row -> publisher.equals(row.get("core_id")))
                    .map(row -> row.get("message")).toList();
            assertEquals(List.of("--REASND is populated; --STAT must be NOT DONE",
                    "--REASND is populated; --STAT must be NOT DONE"), published);
            assertEquals(1,
                    result.sections().issueDetails().stream()
                            .filter(row -> SURVIVOR.equals(row.get("core_id"))
                                    && "CLREASND is populated; --STAT must be NOT DONE"
                                            .equals(row.get("message")))
                            .count(),
                    "the COREJ rule beside it resolves");
        }
    }


    @Test
    void aBundledExpansionIsOneSummaryRowUnderItsDeclaredMessage() throws IOException
    {
        // RV-P51T2a MED-2: the Issue_Summary bundles a `--` expansion across datasets by
        // (core_id, message); the message is the DECLARED one, so the resolved per-dataset
        // texts (BWREASND / CLREASND) do not split the row
        Path rules = corpus(null, null, false);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());
            List<Map<String, Object>> rows = result.sections().issueSummary().stream()
                    .filter(row -> SURVIVOR.equals(row.get("core_id"))).toList();
            assertEquals(1, rows.size(), rows::toString);
            assertEquals("--REASND is populated; --STAT must be NOT DONE",
                    rows.getFirst().get("message"));
            assertEquals("BW, CL", rows.getFirst().get("domain"));
            assertEquals(2, rows.getFirst().get("issues"));
        }
    }

    // ------------------------------------------------------------------
    // B2: the report names the datasets each merged id covered (former_rule_ids)
    // ------------------------------------------------------------------

    private static final String ALIGNED = "COREJ-X-0005";

    private static final String REST = "COREJ-X-0006";

    @SuppressWarnings("unchecked")
    private static @Nullable List<Map<String, Object>> formerRuleIds(StudyValidationResult aResult,
            String aId)
    {
        Map<String, Object> row = aResult.rulesReport().stream()
                .filter(r -> aId.equals(r.get("core_id"))).findFirst().orElseThrow();
        return (List<Map<String, Object>>) row.get("former_rule_ids");
    }


    private static Map<String, Object> former(String aId, String aClass, String... aDatasets)
    {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", aId);
        m.put("class", aClass);
        m.put("datasets", List.of(aDatasets));
        return m;
    }


    @Test
    void theReportNamesTheDatasetsEachMergedIdsOwnScopeCovered() throws IOException
    {
        // the survivor runs on BW and CL; 0002 covered CL, 0005 covered BW only (another map
        // class), so a rating under 0002 follows its finding on CL and on nothing else
        String map = MAP_ROW + ",\n"
                + """
                        "%s": {"survivor": "%s", "class": "ALIGN", "scope": {"Domains": {"Include": ["BW"]}}}"""
                        .formatted(ALIGNED, SURVIVOR);
        Path rules = corpus(map, map, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());

            assertEquals(List.of(former(MERGED, "UNION", "CL"), former(ALIGNED, "ALIGN", "BW")),
                    formerRuleIds(result, SURVIVOR));
            assertEquals(null, formerRuleIds(result, DM_RULE),
                    "a rule nothing was merged into carries no key: its row is unchanged");
        }
    }


    @Test
    void aChainedMergeReportsTheClassOfTheWholeChain() throws IOException
    {
        // RV-P51T2b L3: 0002 -> 0007 (UNION), then 0007 -> the survivor (GENERALISED): the check
        // the survivor runs is not the one 0002 ran, so 0002's identity carries GENERALISED
        String middle = "COREJ-X-0007";
        String map = """
                "%s": {"survivor": "%s", "class": "UNION", "scope": {"Domains": {"Include": ["CL"]}}},
                "%s": {"survivor": "%s", "class": "GENERALISED", "scope": {"Domains": {"Include": ["BW"]}}}"""
                .formatted(MERGED, middle, middle, SURVIVOR);
        Path rules = corpus(map, map, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());

            assertEquals(List.of(former(MERGED, "GENERALISED", "CL"),
                    former(middle, "GENERALISED", "BW")), formerRuleIds(result, SURVIVOR));
        }
    }


    @Test
    void anOverlapSetsNamedAndRestFormersBothNameTheOverlap() throws IOException
    {
        // an overlap set: the general member (REST, its own Scope: every domain) and a per-domain
        // member (CL) both covered CL; the REST one covered BW too
        String map = MAP_ROW + ",\n"
                + """
                        "%s": {"survivor": "%s", "class": "UNION", "scope": {"Domains": {"Include": ["ALL"]}}}"""
                        .formatted(REST, SURVIVOR);
        Path rules = corpus(map, map, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());

            assertEquals(List.of(former(MERGED, "UNION", "CL"), former(REST, "UNION", "BW", "CL")),
                    formerRuleIds(result, SURVIVOR));
        }
    }


    @Test
    void aFormerWhoseScopeCoversNoDatasetOfTheRunIsListedWithNone() throws IOException
    {
        String map = """
                "%s": {"survivor": "%s", "class": "GENERALISED", "scope": {"Domains": {"Include": ["EG"]}}}"""
                .formatted(MERGED, SURVIVOR);
        Path rules = corpus(map, map, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());

            assertEquals(List.of(former(MERGED, "GENERALISED")), formerRuleIds(result, SURVIVOR));
        }
    }


    @Test
    void theV1ExportStripsFormerRuleIds() throws IOException
    {
        Path rules = corpus(MAP_ROW, MAP_ROW, true);
        try (LoggerCapture log = LoggerCapture.attach(LOGGER_NAME))
        {
            StudyValidationResult result = run(log, params(rules).build());

            assertTrue(formerRuleIds(result, SURVIVOR) != null, "present in v2");
            String v1 = String.valueOf(result.sections().toExportDocument());
            assertTrue(!v1.contains("former_rule_ids"), "v1 is frozen: " + v1);
        }
    }

    // ------------------------------------------------------------------
    // The study
    // ------------------------------------------------------------------

    /** A manager serving BW, CL (one populated --REASND each) and a two-subject DM. */
    private static final class Study
    {

        private final Map<Object, String> tableOfRef = new LinkedHashMap<>();

        static IDataTableManager manager()
        {
            Study s = new Study();
            return fake(IDataTableManager.class, s::answer);
        }


        private @Nullable Object answer(Method aMethod, Object[] aArgs)
        {
            return switch (aMethod.getName())
            {
            case "getLibraryRef" -> aArgs[0] instanceof URI uri ? library(uri) : null;
            case "getLibraryMembers" -> Stream.of("BW", "CL", "DM").map(Study::member);
            case "getDataTableRef" -> tableRef((ILibraryMemberRef) aArgs[0]);
            case "getDataTable" -> table(tableOfRef.get(aArgs[0]));
            case "getMetadataLibrary" -> meta();
            default -> null;
            };
        }


        private static IDataTableLibraryRef library(URI aUri)
        {
            return fake(IDataTableLibraryRef.class, (m, a) -> switch (m.getName())
            {
            case "getUri" -> aUri.toString();
            default -> null;
            });
        }


        private static ILibraryMemberRef member(String aName)
        {
            String uri = "file:///study/" + aName.toLowerCase(java.util.Locale.ROOT) + ".csv";
            return fake(ILibraryMemberRef.class, (m, a) -> switch (m.getName())
            {
            case "getName" -> aName;
            case "getUri" -> uri;
            default -> null;
            });
        }


        private IDataTableRef tableRef(ILibraryMemberRef aMember)
        {
            IDataTableRef ref = fake(IDataTableRef.class, (m, a) -> null);
            tableOfRef.put(ref, aMember.getName());
            return ref;
        }


        private static IDataTable table(@Nullable String aName)
        {
            return switch (String.valueOf(aName))
            {
            case "BW" -> MockTable.of().name("BW").col("DOMAIN", "BW", "BW")
                    .col("USUBJID", "S1", "S2").col("BWSTAT", "NOT DONE", "")
                    .col("BWREASND", "SICK", "").build();
            case "CL" -> MockTable.of().name("CL").col("DOMAIN", "CL", "CL")
                    .col("USUBJID", "S1", "S2").col("CLSTAT", "", "NOT DONE")
                    .col("CLREASND", "", "LOST").build();
            default -> MockTable.of().name("DM").col("DOMAIN", "DM", "DM")
                    .col("USUBJID", "S1", "S2").build();
            };
        }


        private static IMetadataLibrary meta()
        {
            return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "custom")
                    .meta(MetadataKeys.STANDARD_VERSION, "1-0")
                    .table(TestMetadataFixtures.table("DM").label("Demographics")
                            .className("Special-Purpose").structure("One record per subject")
                            .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                    .label("Unique Subject Identifier").core("Req")
                                    .role("Identifier").build())
                            .build())
                    .build();
        }
    }
}
