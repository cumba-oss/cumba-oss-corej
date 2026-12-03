package net.cumba.corej.define.conformance.engine;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.ParserConfigurationException;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.cdisc.define.DefineXmlConverter;
import net.cumba.corej.define.conformance.eval.DocumentContext;
import net.cumba.corej.define.conformance.eval.RuleEvaluator;
import net.cumba.corej.define.conformance.eval.RuleResult;
import net.cumba.corej.define.conformance.ordering.GlobalElementOrderingCheck;
import net.cumba.corej.define.conformance.report.Category;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.report.RuleExecution;
import net.cumba.corej.define.conformance.report.Severity;
import net.cumba.corej.define.conformance.rule.ConformanceRule;
import net.cumba.corej.define.conformance.rule.DefineFamilySelectionException;
import net.cumba.corej.define.conformance.rule.DefineRulePackage;
import net.cumba.corej.define.conformance.rule.DefineRulePackageManifest;
import net.cumba.corej.define.conformance.rule.DefineRuleSelectionException;
import net.cumba.corej.define.conformance.rule.DefineVersionUndeterminedException;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import net.cumba.corej.define.conformance.tree.ElementNode;
import net.cumba.corej.define.conformance.tree.ElementNodeBuilder;
import net.cumba.corej.define.conformance.xsd.DefinePrePass;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;

/**
 * The top-level Define-XML conformance engine (plan §3.5). One
 * {@link #validate(DefineConformanceInput)} call runs, in order:
 *
 * <ol>
 * <li>the raw + XSD + classifier pre-pass ({@link DefinePrePass}), producing the pre-pass findings
 * and the detected version;</li>
 * <li>a DOM parse ({@link DefineDomIo#parse}) and normalised-tree build
 * ({@link ElementNodeBuilder#build});</li>
 * <li>the global element-ordering check ({@link GlobalElementOrderingCheck});</li>
 * <li>every declarative rule of the selected packages — {@link #validate} resolves them per run
 * from the requested families at the document's version — evaluated via {@link RuleEvaluator},
 * recording one {@link RuleExecution} per rule.</li>
 * </ol>
 *
 * <p>
 * Findings are assembled in that emission order: pre-pass, ordering, then rules.
 * </p>
 *
 * <h2>Unparseable documents</h2>
 * <p>
 * If the DOM parse throws (not well-formed, DOCTYPE, …) the engine does <b>not</b> propagate the
 * exception. It returns a report carrying the pre-pass findings — the pre-pass already classifies a
 * well-formedness failure as {@code PMDA-OD0001} — plus, for a document refused for its DOCTYPE
 * declaration (XXE hardening; the document may be well-formed), always one synthetic
 * {@code DEFINE-XML-XSD} ({@link Category#XSD}, {@link Severity#ERROR}) finding naming the refusal,
 * whatever else the pre-pass found. The execution summary is empty in that case (no rule ran). A
 * parser that cannot be hardened is an environment fault, not a document finding: it throws
 * {@link IllegalStateException}.
 * </p>
 */
public final class DefineConformanceEngine
{

    /** Synthetic rule id for a DOCTYPE refusal (the DOM parse's XXE hardening). */
    private static final String XSD_FALLBACK_RULE_ID = "DEFINE-XML-XSD";

    /**
     * The feature the DOM parse refuses a DOCTYPE with — named verbatim in the refusal in every JDK
     * locale.
     */
    private static final String DOCTYPE_BAN_FEATURE = "http://apache.org/xml/features/disallow-doctype-decl";

    private static final System.Logger LOGGER = System
            .getLogger(DefineConformanceEngine.class.getName());

    /**
     * The corpus, when the caller supplied one. {@code null} means this engine resolves its own
     * rules from {@link DefineConformanceInput}, which it cannot do until {@link #validate} has
     * read the document and learned its Define-XML version.
     */
    private final @Nullable List<ConformanceRule> explicitRules;

    private final GlobalElementOrderingCheck orderingCheck = new GlobalElementOrderingCheck();

    private final RuleEvaluator evaluator = new RuleEvaluator();

    /**
     * Builds an engine that resolves its own rules, per run, from the
     * {@link DefineConformanceInput} handed to {@link #validate}: the packages for the requested
     * families at the document's Define-XML version.
     *
     * <p>
     * ⚑ This used to load the whole YAML corpus eagerly via {@code RuleRepository.loadDefault()}.
     * It cannot any more, and the reason is ordering rather than taste: a package is keyed by
     * {@code (family, version)}, and the version is a property of the document, which no-one has
     * read at construction time. Selection therefore happens inside {@code validate}, immediately
     * after the pre-pass resolves the version — mirroring {@code StudyValidationService}, where the
     * caller states its selection and the service performs the lookup.
     * </p>
     */
    public DefineConformanceEngine()
    {
        explicitRules = null;
    }


    /**
     * Builds an engine over a supplied rule set (test/fixture and embedder entry point). Rejects an
     * empty corpus so a mispathed / empty rules directory can never validate a document and report
     * it clean — the same fail-loud guarantee {@link RuleRepository#loadResolved} enforces, applied
     * at the engine boundary too.
     */
    public DefineConformanceEngine(List<ConformanceRule> aRules)
    {
        if (aRules.isEmpty())
        {
            throw new IllegalStateException(
                    "no Define-XML conformance rules supplied — refusing to validate against an "
                            + "empty corpus (a clean report on an empty ruleset would be misleading)");
        }
        explicitRules = List.copyOf(aRules);
    }


    /** Validates a document, timestamping the report with {@link Instant#now()}. */
    public DefineConformanceReport validate(DefineConformanceInput aInput)
    {
        return validate(aInput, Instant.now());
    }


    /**
     * Validates a document, using {@code aGeneratedAt} as the report timestamp (so tests can pin
     * it). Reading the define.xml bytes is the only failure that escapes as an exception
     * ({@link UncheckedIOException}); a parseable-but-invalid or unparseable document is reported,
     * never thrown (see class javadoc).
     */
    public DefineConformanceReport validate(DefineConformanceInput aInput, Instant aGeneratedAt)
    {
        byte[] bytes;
        try
        {
            bytes = Files.readAllBytes(aInput.defineXml());
        }
        catch (IOException e)
        {
            throw new UncheckedIOException("cannot read " + aInput.defineXml(), e);
        }

        DefinePrePass.Result prePass = DefinePrePass.run(bytes);
        List<ConformanceFinding> prePassFindings = prePass.findings();

        // Define-XML 1.0 is outside this validator's scope (plan §2.5): the rule corpus is 2.0/2.1
        // only, so running it against a 1.0 document would emit meaningless findings. Short-circuit
        // with the detected version preserved and a single out-of-scope finding — unless the caller
        // forces a version override (then honour it, they know what they're doing).
        // Blank-aware like resolveVersion and selectRules: a blank override is ABSENT, not a
        // version — a null-only test here let versionOverride("") skip this short-circuit and
        // validate a 1.0 document against the 2.1 corpus, labelled "2.1", with the
        // DEFINE-XML-UNSUPPORTED declaration missing.
        if (isBlank(aInput.versionOverride())
                && prePass.version() == DefineXmlConverter.Version.V1_0)
        {
            return outOfScopeReport(aInput, aGeneratedAt, prePassFindings);
        }

        String version = resolveVersion(aInput.versionOverride(), prePass.version());

        // ⛔ PARSE BEFORE SELECTING. A not-well-formed document has no detectable version, and
        // selectRules refuses an unknown version by design (D10) — so selecting first turned
        // "broken XML" into "state --define-version", threw out of validate(), and destroyed the
        // unparseableReport path below that this class promises never to throw past. Selection
        // needs the version; reporting an unparseable document does not need the rules.
        Document document;
        try
        {
            document = DefineDomIo.parse(new ByteArrayInputStream(bytes));
        }
        catch (ParserConfigurationException e)
        {
            // the environment, not the document: the same answer as XsdValidator's
            throw new IllegalStateException("cannot harden the Define-XML DOM parser", e);
        }
        catch (IOException | SAXException e)
        {
            return unparseableReport(aInput, version, aGeneratedAt, prePassFindings,
                    isDoctypeRefusal(e));
        }

        SelectedRules selected = explicitRules != null ? new SelectedRules(explicitRules, null)
                : selectRules(aInput, version, prePass.version());
        List<ConformanceRule> rules = selected.rules();

        ElementNode root = ElementNodeBuilder.build(document);
        DocumentContext context = new DocumentContext(root, version, aInput.ctProvider(),
                aInput.resolvedSubmissionFolder().orElse(null),
                ElementNodeBuilder.stylesheetHrefs(document), aInput.libraryProvider(),
                aInput.leafFileProbe());

        List<ConformanceFinding> orderingFindings = orderingCheck.check(root);

        List<ConformanceFinding> ruleFindings = new ArrayList<>();
        List<RuleExecution> executions = new ArrayList<>();
        for (ConformanceRule rule : rules)
        {
            RuleResult result = evaluator.evaluate(rule, context);
            ruleFindings.addAll(result.findings());
            executions.add(
                    new RuleExecution(rule.ruleId(), result.status(), result.findings().size()));
        }

        List<ConformanceFinding> all = new ArrayList<>(
                prePassFindings.size() + orderingFindings.size() + ruleFindings.size());
        all.addAll(prePassFindings);
        all.addAll(orderingFindings);
        all.addAll(ruleFindings);
        return new DefineConformanceReport(aInput.defineXml().toString(), version, aGeneratedAt,
                all, executions, selected.corpus());
    }


    /**
     * A report for a Define-XML 1.0 document: the version is labelled {@code "1.0"} (not
     * mislabelled 2.1), the pre-pass findings are kept, and one {@code DEFINE-XML-UNSUPPORTED}
     * finding records that the 2.0/2.1 rule corpus was not run. Empty execution summary.
     */
    private static DefineConformanceReport outOfScopeReport(DefineConformanceInput aInput,
            Instant aGeneratedAt, List<ConformanceFinding> aPrePassFindings)
    {
        List<ConformanceFinding> findings = new ArrayList<>(aPrePassFindings);
        findings.add(ConformanceFinding.builder() //
                .ruleId("DEFINE-XML-UNSUPPORTED") //
                .message("Define-XML 1.0 is outside this validator's scope; the 2.0/2.1 "
                        + "conformance rules were not evaluated.") //
                .category(Category.XSD) //
                .severity(Severity.WARNING) //
                .build());
        return new DefineConformanceReport(aInput.defineXml().toString(), "1.0", aGeneratedAt,
                findings, List.of());
    }


    /**
     * Whether the parse failed because the document carries a DOCTYPE declaration, which
     * {@code DefineDomIo} refuses ({@code disallow-doctype-decl}, XXE hardening) even when the
     * document is well-formed and schema-valid. It matches the feature URI, which the JDK parser
     * inserts verbatim into the refusal in every locale — never the bare token {@code DOCTYPE},
     * which other parser messages quote too (an undeclared entity named {@code DOCTYPE}, a
     * duplicate attribute so named) and which would label a non-well-formed document a DOCTYPE
     * refusal.
     */
    private static boolean isDoctypeRefusal(Exception aFailure)
    {
        return aFailure instanceof SAXException && aFailure.getMessage() != null
                && aFailure.getMessage().contains(DOCTYPE_BAN_FEATURE);
    }


    private static DefineConformanceReport unparseableReport(DefineConformanceInput aInput,
            String aVersion, Instant aGeneratedAt, List<ConformanceFinding> aPrePassFindings,
            boolean aDoctypeRefused)
    {
        List<ConformanceFinding> findings = new ArrayList<>(aPrePassFindings);
        // A refusal without a DOCTYPE needs nothing more: the pre-pass runs the schema validator
        // over the same bytes with the same hardening (minus disallow-doctype-decl) and reports
        // every well-formedness fatal as PMDA-OD0001 — the build-time guard is
        // DefineConformanceEngineEdgesTest#everyDomRefusalWithoutADoctypeCarriesAPrePassFatal.
        if (aDoctypeRefused)
        {
            // CJ-2 D1, A7-6: a DOCTYPE refusal is named as such — the document may well be
            // well-formed — also beside schema findings, which do not say that no rule ran
            findings.add(ConformanceFinding.builder() //
                    .ruleId(XSD_FALLBACK_RULE_ID) //
                    .message("refused: the document carries a DOCTYPE declaration (not accepted,"
                            + " XXE hardening)") //
                    .category(Category.XSD) //
                    .severity(Severity.ERROR) //
                    .build());
        }
        return new DefineConformanceReport(aInput.defineXml().toString(), aVersion, aGeneratedAt,
                findings, List.of());
    }


    /**
     * Resolves the rule packages for this run: one per requested family (or per published family in
     * every-published mode, DF3), at the document's Define-XML version, plus any additive
     * {@code --define-rules-file} site package. Family names are data: each is resolved against the
     * loaded {@code packages.json} ignoring case, an unknown one is refused naming what the
     * manifest publishes, and a manifest-resolved package is held to its entry (guard 1) while a
     * site package is held only to published names (guard 1a).
     *
     * <p>
     * Two things are hard errors here rather than defaults, both because a wrong answer would be
     * silent:
     * </p>
     * <ul>
     * <li><b>No family named</b> and every-published mode not chosen. Before 2026-09-01 an
     * unspecified selection meant "load every rule of both sheets" — a decision no caller had made,
     * and one that quietly changed meaning as the corpus grew.</li>
     * <li><b>No version known.</b> The old code fell back to {@code "2.1"} for an undetectable
     * document. That was survivable when the version only drove a per-rule gate; now it picks the
     * <em>package</em>, so an undetectable document would be validated against a version nobody
     * chose. State it with {@code --define-version} instead.</li>
     * </ul>
     */
    private static SelectedRules selectRules(DefineConformanceInput aInput, String aVersion,
            DefineXmlConverter.@Nullable Version aDetected)
    {
        if (aInput.families().isEmpty() && !aInput.everyPublishedFamily())
        {
            throw new DefineRuleSelectionException(
                    "no Define-XML rule family selected — name at least one family the corpus"
                            + " publishes (CLI: --define-family)"
                            + publishedFamiliesBestEffort(aInput)
                            + ". There is deliberately no default: running every"
                            + " family is a choice, not an absence of one.");
        }
        // Blank-aware, matching resolveVersion: it treats a blank override as absent, so
        // testing only for null here let "" past the refusal and straight into the 2.1
        // fallback this exists to close. Not reachable from the CLI, which normalises
        // blank to null — but an embedder passing cfg.getOrDefault(..., "") would hit it.
        if (isBlank(aInput.versionOverride()) && aDetected == null)
        {
            // DV4: its own type — the corpus is fine, the caller states the version — so a front
            // end never reports it as "rules could not be loaded" with a corpus remedy.
            throw new DefineVersionUndeterminedException("the Define-XML version of "
                    + aInput.defineXml() + " could not be determined, and it selects the rule"
                    + " package to validate against. State it explicitly: 2.0 or 2.1"
                    + " (CLI: --define-version).");
        }

        Path dir = RuleRepository
                .resolveRulesDir(aInput.rulesDir() == null ? null : aInput.rulesDir().toString(),
                        System.getenv(RuleRepository.ENV_RULES_DIR),
                        System.getProperty(RuleRepository.SP_RULES_DIR))
                .orElseThrow(() -> new DefineRuleSelectionException(
                        "no Define-XML rules directory configured. Set --define-rules-dir, "
                                + RuleRepository.ENV_RULES_DIR + ", -D"
                                + RuleRepository.SP_RULES_DIR + ", or create "
                                + RuleRepository.DEFAULT_RULES_DIR + "."));

        DefineRulePackageManifest manifest;
        try
        {
            manifest = DefineRulePackageManifest.load(dir);
        }
        catch (IOException e)
        {
            throw new DefineRuleSelectionException(
                    "cannot read the Define-XML rule manifest in " + dir, e);
        }

        List<DefineRulePackage> packages = new ArrayList<>();
        List<Path> sources = new ArrayList<>();
        int counted = 0;
        for (String requested : selectFamilies(aInput, manifest, aVersion, dir).run())
        {
            // Names are resolved against the loaded packages.json, ignoring case: the manifest's
            // own spelling is what find/versionsFor and the messages use. An unknown name is a
            // selection fault naming what IS published, as the data side's unknown-package error.
            String family = manifest.canonicalFamily(requested).orElseThrow(
                    () -> new DefineFamilySelectionException("unknown Define-XML rule family \""
                            + requested + "\" — " + dir.resolve(DefineRulePackageManifest.FILE_NAME)
                            + " publishes: " + String.join(", ", manifest.families())));
            DefineRulePackageManifest.Entry entry = manifest.find(family, aVersion)
                    .orElseThrow(() -> new DefineFamilySelectionException(
                            "no " + family + " rule package published for Define-XML " + aVersion
                                    + " in " + dir + " (published for that family: "
                                    + manifest.versionsFor(family) + ")"));
            Path file = dir.resolve(entry.file());
            if (!Files.isRegularFile(file))
            {
                throw new DefineRuleSelectionException("the manifest in " + dir + " names "
                        + entry.file()
                        + ", which is not there — the corpus is inconsistent with its index");
            }
            DefineRulePackage pkg = RuleRepository.loadPackage(file);
            requireFamily(pkg, entry, file);
            packages.add(pkg);
            sources.add(file);
            counted += entry.ruleCount();
        }
        for (Path site : aInput.rulesFiles())
        {
            // Additive site packages have no manifest entry to match; only a PRESENT family or
            // Rule_Set that no published family matches is refused — what the closed enum refused.
            DefineRulePackage pkg = RuleRepository.loadPackage(site);
            requirePublished(pkg, manifest, site);
            packages.add(pkg);
            sources.add(site);
        }
        List<ConformanceRule> selected = RuleRepository.combine(packages, sources);
        // packages.json documents ruleCount as a cheap corruption check; until now nothing in
        // production read it. A package truncated after the manifest was written loads fewer
        // rules than the index claims, and every rule it lost simply stops firing.
        // Additive files can only ADD — loadPackages has already rejected duplicates — so the
        // reconciliation holds as an INEQUALITY even when one is present. Skipping the check
        // outright whenever --define-rules-file was passed would switch corruption detection off
        // in exactly the configuration the container entrypoint recommends for site rules.
        boolean fewerThanIndexed = selected.size() < counted;
        boolean countDisagrees = aInput.rulesFiles().isEmpty() && selected.size() != counted;
        if (fewerThanIndexed || countDisagrees)
        {
            throw new DefineRuleSelectionException("the Define-XML corpus in " + dir
                    + " is corrupt: its manifest accounts for " + counted
                    + " rules but the selected packages hold " + selected.size()
                    + ". If you edited a package by hand, update its ruleCount in packages.json.");
        }
        return new SelectedRules(selected, manifest.corpus());
    }

    /**
     * The rules a run validates with, and the provenance of the corpus they came from ({@code null}
     * for explicit rules or a manifest without it; RSD-C17 of
     * {@code PLAN-feature-rule-view-source-docs.md}).
     */
    private record SelectedRules(List<ConformanceRule> rules,
            DefineRulePackageManifest.@Nullable Corpus corpus)
    {
    }


    /**
     * Which families this run resolves packages for.
     *
     * @param run
     *            the families to resolve, in the caller's spelling (explicit mode) or the
     *            manifest's (every-published mode)
     * @param skipped
     *            every-published mode only: published families without a package at the document's
     *            version, logged and left out (DF3 (a))
     */
    record FamilySelection(List<String> run, List<String> skipped)
    {
    }

    /**
     * The families a run covers. Explicit mode hands the named families through unchanged — each is
     * then resolved and refused if the manifest does not publish it at the document's version, as
     * on the CLI. Every-published mode (DF3 (a)) takes the manifest's families that publish
     * {@code aVersion}, logs the ones that do not, and refuses only when none does.
     *
     * <p>
     * Package-private for {@code DefineConformanceSelectionTest}.
     * </p>
     */
    static FamilySelection selectFamilies(DefineConformanceInput aInput,
            DefineRulePackageManifest aManifest, String aVersion, Path aDir)
    {
        if (!aInput.everyPublishedFamily())
        {
            return new FamilySelection(aInput.families(), List.of());
        }
        List<String> run = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String family : aManifest.families())
        {
            (aManifest.find(family, aVersion).isPresent() ? run : skipped).add(family);
        }
        if (run.isEmpty())
        {
            throw new DefineFamilySelectionException("no Define-XML rule family publishes version "
                    + aVersion + " in " + aDir + " (published: " + aManifest.families() + " at "
                    + aManifest.packages().stream().map(DefineRulePackageManifest.Entry::version)
                            .distinct().toList()
                    + ")");
        }
        // Written only in every-published mode, so the CLI — which keeps its mandatory
        // --define-family — logs exactly what it logged before this mode existed.
        LOGGER.log(System.Logger.Level.INFO,
                "Define-XML rule families run for " + aVersion + ": " + run
                        + (skipped.isEmpty() ? ""
                                : "; skipped (no package for " + aVersion + "): " + skipped));
        return new FamilySelection(List.copyOf(run), List.copyOf(skipped));
    }


    /**
     * Guard 1 (PLAN-define-families-from-packages §5.5): a package the manifest resolved must carry
     * the family its entry names, and every rule in it must carry that family as its
     * {@code Rule_Set}. With an open family set this is what the closed enum used to catch for free
     * — a typo in the manifest, the package or a rule would otherwise mint a family of its own and
     * report under it. Compared ignoring case; the refusal names the file, the rule and both
     * values. Site packages are NOT held to this (they have no entry), see
     * {@link #requirePublished}.
     */
    private static void requireFamily(DefineRulePackage aPackage,
            DefineRulePackageManifest.Entry aEntry, Path aFile)
    {
        String expected = aEntry.family();
        String family = aPackage.family();
        if (family == null || family.isBlank())
        {
            throw new DefineRuleSelectionException("rule package " + aFile
                    + " declares no family, but packages.json lists it under \"" + expected
                    + "\" — the corpus is inconsistent with its index");
        }
        if (!family.equalsIgnoreCase(expected))
        {
            throw new DefineRuleSelectionException("rule package " + aFile + " declares family \""
                    + family + "\", but packages.json lists it under \"" + expected
                    + "\" — the corpus is inconsistent with its index");
        }
        for (ConformanceRule rule : aPackage.rules().values())
        {
            String ruleSet = rule.ruleSet();
            if (ruleSet == null || ruleSet.isBlank())
            {
                throw new DefineRuleSelectionException("rule " + rule.ruleId() + " in " + aFile
                        + " has no Rule_Set, but its package's family is \"" + family + "\"");
            }
            if (!ruleSet.equalsIgnoreCase(family))
            {
                throw new DefineRuleSelectionException(
                        "rule " + rule.ruleId() + " in " + aFile + " has Rule_Set \"" + ruleSet
                                + "\", but its package's family is \"" + family + "\"");
            }
        }
    }


    /**
     * Guard 1a (PLAN-define-families-from-packages §5.5, M-1): a site package
     * ({@code --define-rules-file}) may omit its {@code family} and its rules' {@code Rule_Set},
     * and a rule may name a family other than its package's — but a value that IS present must name
     * a family the manifest publishes (ignoring case), because an unpublished string would silently
     * mint a family and a finding category of its own. That is exactly what the closed enum
     * refused, so everything the enum loaded still loads.
     */
    private static void requirePublished(DefineRulePackage aPackage,
            DefineRulePackageManifest aManifest, Path aFile)
    {
        String family = aPackage.family();
        if (family != null && !family.isBlank() && aManifest.canonicalFamily(family).isEmpty())
        {
            throw new DefineRuleSelectionException("rule package " + aFile + " declares family \""
                    + family + "\", which the loaded packages.json does not publish (published: "
                    + String.join(", ", aManifest.families()) + ")");
        }
        for (ConformanceRule rule : aPackage.rules().values())
        {
            String ruleSet = rule.ruleSet();
            if (ruleSet != null && !ruleSet.isBlank()
                    && aManifest.canonicalFamily(ruleSet).isEmpty())
            {
                throw new DefineRuleSelectionException(
                        "rule " + rule.ruleId() + " in " + aFile + " has Rule_Set \"" + ruleSet
                                + "\", which the loaded packages.json does not publish (published: "
                                + String.join(", ", aManifest.families()) + ")");
            }
        }
    }


    /**
     * For the "no family selected" refusal: the families the corpus publishes, when the directory
     * resolves and its manifest reads — best effort, so the refusal keeps its place before the
     * version and directory checks and any fault there surfaces through them, not here.
     */
    private static String publishedFamiliesBestEffort(DefineConformanceInput aInput)
    {
        try
        {
            return RuleRepository.resolveRulesDir(
                    aInput.rulesDir() == null ? null : aInput.rulesDir().toString(),
                    System.getenv(RuleRepository.ENV_RULES_DIR),
                    System.getProperty(RuleRepository.SP_RULES_DIR)).map(dir ->
                    {
                        try
                        {
                            return "; " + dir.resolve(DefineRulePackageManifest.FILE_NAME)
                                    + " publishes: " + String.join(", ",
                                            DefineRulePackageManifest.load(dir).families());
                        }
                        catch (IOException | IllegalStateException _)
                        {
                            return "";
                        }
                    }).orElse("");
        }
        catch (IllegalStateException _)
        {
            return "";
        }
    }


    private static boolean isBlank(@Nullable String aValue)
    {
        return aValue == null || aValue.isBlank();
    }


    /**
     * The effective version string the applicable-version gate uses: the explicit override when
     * given, else the pre-pass detected version mapped to {@code "2.0"}/{@code "2.1"}. An
     * undetected version falls back to {@code "2.1"} — the newest — mirroring the pre-pass'
     * newest-schema default.
     *
     * <p>
     * ⚠ That fallback survives only for an engine built over an <b>explicit</b> rule list, where
     * the version merely gates rules that are already loaded. When the engine selects its own
     * packages the version <em>chooses</em> them, and {@link #selectRules} refuses an undetected
     * version outright rather than silently validating against 2.1.
     * </p>
     */
    private static String resolveVersion(@Nullable String aOverride,
            DefineXmlConverter.@Nullable Version aDetected)
    {
        if (aOverride != null && !aOverride.isBlank())
        {
            return aOverride;
        }
        if (aDetected == DefineXmlConverter.Version.V2_0)
        {
            return "2.0";
        }
        return "2.1";
    }

}
