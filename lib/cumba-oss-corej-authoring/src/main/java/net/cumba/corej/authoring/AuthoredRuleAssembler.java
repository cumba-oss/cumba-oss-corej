package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.authoring.RuleDiagnostic.Document;
import net.cumba.corej.authoring.RuleDiagnostic.Severity;
import net.cumba.corej.authoring.RuleDiagnostic.TextRange;
import net.cumba.corej.authoring.RuleDiagnostic.YamlPath;
import net.cumba.corej.core.LfJson;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleClassifier;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.model.Executability;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.StandardRef;
import org.jspecify.annotations.Nullable;

/**
 * The per-rule half of corpus assembly, in main scope: an authored check (the {@code rules-src}
 * split-storage YAML) plus its optional docs sidecar become the packaged rule node exactly as
 * {@code RuleCorpusGenerator} emits it, and that node is loaded through {@link RulePackageLoader}
 * so the caller holds the engine's own view of the rule.
 *
 * <h2>One implementation, two consumers</h2>
 *
 * <p>
 * {@code cumba-corej-rules}' {@code RuleStorageAssembler} drives {@link #rebuildRule} over the
 * whole corpus (that is what the corpus gate proves); the rule editor drives {@link #assemble} over
 * one rule at a time. Both paths run the same code, so an editor's verdict on a rule is the gate's
 * verdict ({@code PLAN-rule-authoring-api} §3.1). ⛔ Nothing here may hold a transform the corpus
 * generator does not run, or the reverse.
 * </p>
 *
 * <h2>What assembly is — and is not</h2>
 *
 * <p>
 * Assembly is a pure join of the rule's own fields: the check minus {@code Standards}, plus the
 * {@code Authorities} tree rebuilt from {@code Standards} with the sidecar's {@code Citations}
 * re-attached, plus a <em>validation-only</em> Sensitivity derivation (the derived value is never
 * written; {@code RulePackageLoader.finishLoad} re-derives it at load). The released shape then
 * drops {@code Source} / {@code Source_Proposed} and collapses {@code Authorities}
 * ({@link ReleaseShapeTrimmer}). Provider {@code Requirements} are no longer materialised (owner
 * ruling 2026-09-08). ⚠ Because this code now ships in a jar, a corpus regenerated against a stale
 * installed engine can differ from one regenerated against the current one — see
 * {@link AuthoringProvenance}.
 * </p>
 *
 * <h2>One id, one {@code Scope} per package (the leg {@code Scope})</h2>
 *
 * <p>
 * A {@code Standards[].Standards[]} entry may carry its own {@code Scope}; it <b>replaces</b> the
 * rule's {@code Scope} in the package of that entry's {@code (Name, Version)} — the packaged rule
 * format and the engine's loader are unchanged, since a package already holds one variant per id
 * ({@code PLAN-bugfix-corej-rule-per-domain-copies} section 3.11). The package view is
 * {@link #rebuildRule(JsonNode, JsonNode, String, String)} /
 * {@link #assemble(String, String, List, StandardVersion)}; {@link #scopeOf} answers it. ⛔ The leg
 * {@code Scope} never reaches {@code Authorities}. ⚠ The package-blind
 * {@link #rebuildRule(JsonNode, JsonNode)} refuses a rule carrying a leg {@code Scope}: a caller
 * that reads only the default would ship the default scope to every package, silently. An empty leg
 * {@code Scope} ({@code Scope:} with no value) is no leg {@code Scope}: it is absent, as any empty
 * template field.
 * </p>
 */
public final class AuthoredRuleAssembler
{

    private static final YAMLFactory YAML_FACTORY = new YAMLFactory();

    private static final ObjectMapper YAML = new ObjectMapper(YAML_FACTORY);

    /**
     * The tree reader every authored file goes through — the editor's {@link #assemble} and the
     * corpus tools' {@link #readYamlTree} alike: a token after the first document's root is an
     * error, not a silently dropped second document (pack-2 review 8a-A F4). It reads through
     * {@link StrictYamlParser} ({@link #readStrict}), so a duplicate key or an alias is refused too
     * ({@code PLAN-feature-rule-editor-extras} C2 / C3).
     */
    private static final ObjectReader YAML_TREE = YAML.readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .setDefaultPrettyPrinter(LfJson.prettyPrinter());

    /**
     * Binds a {@code rules-src} check node to {@link Rule} for derivation. Lenient because the
     * source YAML carries authoring-only blocks ({@code Standards}, {@code Source}) that the
     * runtime model does not model.
     */
    private static final ObjectMapper LENIENT = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    /**
     * The {@code Executability} value that parks a rule — {@link Executability#NOT_EXECUTABLE}'s
     * authored form. Taken from the enum rather than re-typed, so a rename cannot silently turn the
     * skip into a no-op.
     */
    public static final String NOT_EXECUTABLE = Executability.NOT_EXECUTABLE.getJsonValue();

    /** The placeholder id of a check that carries no {@code Core.Id}. */
    public static final String UNKNOWN_ID = "<unknown>";

    private static final String STANDARDS = "Standards";

    /** A {@code Standards} entry's leg of an Integrated Standard (the TIG leg, TX-D7). */
    private static final String SUBSTANDARD = "Substandard";

    private static final String REFERENCES = "References";

    /**
     * The rule's dataset scope — and, inside one {@code Standards} entry, that leg's <b>own</b>
     * scope, which replaces the rule's for the leg's package ({@code
     * PLAN-bugfix-corej-rule-per-domain-copies} section 3.11: one id, a {@code Scope} per version).
     */
    private static final String SCOPE = "Scope";

    private static final String CITATIONS = "Citations";

    private static final String ORGANIZATION = "Organization";

    /** The code of a check (or docs sidecar) that holds a second YAML document. */
    public static final String MULTI_DOCUMENT = "MULTI_DOCUMENT";

    /**
     * The code of a check (or docs sidecar) with a duplicate mapping key: a YAML reader keeps only
     * the last value, so the earlier one would vanish without a word ({@link StrictYamlParser}).
     */
    public static final String DUPLICATE_KEY = "DUPLICATE_KEY";

    /**
     * The code of a check (or docs sidecar) holding a YAML alias ({@code *a}): Jackson's YAML
     * parser reads it as the anchor's name, not the anchored node, so the rule would load a wrong
     * value without a word ({@link StrictYamlParser}).
     */
    public static final String ALIAS_UNSUPPORTED = "ALIAS_UNSUPPORTED";

    /** The code of a {@code Standards} block {@link #buildAuthorities} cannot join. */
    public static final String STANDARDS_SHAPE = "STANDARDS_SHAPE";

    /** The code of a load failure whose root cause is an expression the parser refused. */
    public static final String EXPRESSION_SYNTAX = "EXPRESSION_SYNTAX";

    /** The code of a docs sidecar whose {@code Core} names another rule. */
    public static final String DOC_CORE_MISMATCH = "DOC_CORE_MISMATCH";

    private AuthoredRuleAssembler()
    {
    }

    // ---- the editor's entry point ---------------------------------------------------------


    /**
     * Assemble, package and load one authored rule.
     *
     * <p>
     * Never throws for a defect in the rule: a YAML syntax error, a missing {@code Core.Id}, an
     * underivable {@code Sensitivity}, a parked rule and every per-rule load error / warning come
     * back as {@link RuleDiagnostic}s; the nodes are still produced wherever the input allows.
     * </p>
     *
     * @param aCheckYaml
     *            the check file's text
     * @param aDocYaml
     *            the docs sidecar's text, or {@code null} when the rule has none
     * @param aPackageStandards
     *            the {@code standards} declaration of the package the rule is loaded in
     *            ({@link PackageStandardsMap#forPackage}); empty for a package declaring none
     * @return the assembled rule
     */
    public static AssembledRule assemble(String aCheckYaml, @Nullable String aDocYaml,
            List<StandardRef> aPackageStandards)
    {
        return assemble(aCheckYaml, aDocYaml, aPackageStandards, null);
    }


    /**
     * {@link #assemble(String, String, List)} as one package sees the rule: when {@code aPackage}
     * names a package the check belongs to ({@link #belongs}), the canonical node, the packaged
     * node and the loaded rule carry that package's {@code Scope} ({@link #scopeOf}: the leg's own,
     * else the rule's). For {@code null}, or a package the rule is no member of (a scenario may
     * declare one), it is the rule's own view — and then every leg {@code Scope} is loaded too, so
     * a leg {@code Scope} the loader refuses is a diagnostic at its own path, as the corpus gate
     * would refuse that leg's package.
     *
     * @param aCheckYaml
     *            the check file's text
     * @param aDocYaml
     *            the docs sidecar's text, or {@code null}
     * @param aPackageStandards
     *            the {@code standards} declaration of the package the rule is loaded in
     * @param aPackage
     *            the package whose view to assemble, or {@code null} for the rule's own view
     * @return the assembled rule
     */
    public static AssembledRule assemble(String aCheckYaml, @Nullable String aDocYaml,
            List<StandardRef> aPackageStandards, @Nullable StandardVersion aPackage)
    {
        Objects.requireNonNull(aCheckYaml, "check YAML");
        Objects.requireNonNull(aPackageStandards, "package standards");
        List<RuleDiagnostic> diagnostics = new ArrayList<>();
        YamlLocations locations = YamlLocations.index(aCheckYaml);
        if (locations.secondDocument() != null)
        {
            diagnostics.add(multiDocument("check", locations, Document.CHECK));
            return new AssembledRule(UNKNOWN_ID, null, null, null, diagnostics, false);
        }

        JsonNode check = readYaml(aCheckYaml, "YAML_SYNTAX", "check", diagnostics, Document.CHECK);
        if (check == null || !check.isObject())
        {
            if (check != null)
            {
                diagnostics.add(new RuleDiagnostic("NOT_A_MAPPING", Severity.ERROR,
                        "the check file is not a YAML mapping", new YamlPath(List.of()), null));
            }
            return new AssembledRule(UNKNOWN_ID, null, null, null, diagnostics, false);
        }
        String coreId = textOrNull(check.path("Core").path("Id"));
        if (coreId == null)
        {
            YamlPath path = YamlPath.of("Core/Id");
            diagnostics.add(new RuleDiagnostic("CORE_ID_MISSING", Severity.ERROR,
                    "Core.Id is missing", path, locations.rangeOf(path)));
            coreId = UNKNOWN_ID;
        }
        JsonNode doc = readDoc(aDocYaml, coreId, diagnostics);

        boolean parked = isParked(check);
        // the package view, decided before anything is derived: a leg Scope is the rule's Scope
        // there (the shape is checked first — a malformed Standards block has no package view)
        boolean shaped = standardsShapeProblem(check) == null;
        StandardVersion view = shaped && aPackage != null
                && belongs(check, aPackage.name(), aPackage.version()) ? aPackage : null;
        boolean packageView = view != null;
        JsonNode source = view != null ? packageView(check, view.name(), view.version()) : check;
        if (parked)
        {
            YamlPath path = YamlPath.of("Executability");
            diagnostics.add(new RuleDiagnostic("PARKED", Severity.INFO,
                    "parked: Executability \"" + NOT_EXECUTABLE
                            + "\" — the rule is omitted from every package and never loaded",
                    path, locations.rangeOf(path)));
        }
        // A parked rule is dropped by the corpus gate before anything is derived for it, so its
        // Sensitivity is not derived here either (PACK 3 ride-along; the rule editor's analysis in
        // cumba-corej-rule-editor-rest filtered the SENSITIVITY_UNDERIVABLE diagnostic of a parked
        // rule itself, a workaround this makes redundant).
        if (!parked)
        {
            try
            {
                requireDerivableSensitivity(source);
            }
            catch (IllegalStateException e)
            {
                // A rule that cannot be BOUND (a malformed Check) fails the derivation too; that
                // is the load step's finding, reported once there with the expression's position.
                if (!(e.getCause() instanceof JsonProcessingException))
                {
                    YamlPath path = YamlPath.of("Sensitivity");
                    diagnostics.add(new RuleDiagnostic("SENSITIVITY_UNDERIVABLE", Severity.ERROR,
                            String.valueOf(e.getMessage()), path, locations.rangeOf(path)));
                }
            }
        }
        ShapeProblem shape = standardsShapeProblem(check);
        if (shape != null)
        {
            // buildAuthorities cannot join this shape — no node rather than an NPE / CCE out of a
            // method that never throws for a defect in the rule (review 8a-A F2)
            diagnostics.add(new RuleDiagnostic(STANDARDS_SHAPE, Severity.ERROR, shape.message(),
                    shape.path(), locations.rangeOf(shape.path())));
            return new AssembledRule(coreId, null, null, null, diagnostics, parked);
        }
        ObjectNode canonical = assembleNode(source, doc);
        JsonNode packaged = packagedRuleNode(canonical, coreId);

        Rule rule = null;
        if (!parked && !UNKNOWN_ID.equals(coreId))
        {
            try
            {
                // DEBUG, not INFO: here one package is one edit, not one run (editor note)
                RulePackage pkg = RulePackageLoader.loadFromString(
                        packageJson(packaged, coreId, aPackageStandards),
                        System.Logger.Level.DEBUG);
                rule = pkg.getRules() == null ? null : pkg.getRules().get(coreId);
                if (rule == null)
                {
                    diagnostics.add(new RuleDiagnostic("NOT_LOADED", Severity.ERROR,
                            "the loader returned no rule under " + coreId, null, null));
                }
                else
                {
                    diagnostics.addAll(LoadErrorDiagnostics.of(rule, locations));
                }
            }
            catch (IOException | RuntimeException e)
            {
                diagnostics.add(loadFailure(e, coreId, locations));
            }
            if (!packageView)
            {
                diagnostics.addAll(legScopeDiagnostics(check, doc, coreId, aPackageStandards,
                        locations, diagnostics));
            }
        }
        return new AssembledRule(coreId, rule, canonical, packaged, diagnostics, parked);
    }


    /**
     * The diagnostics only a leg {@code Scope} raises: each distinct leg {@code Scope} is assembled
     * and loaded as its package view, and what that load reports about {@code Scope} is reported at
     * the leg's {@code Scope} path ({@code /Standards/0/Standards/1/Scope/…}). A diagnostic the
     * rule's own view already raised (same code, same message) is not repeated.
     */
    private static List<RuleDiagnostic> legScopeDiagnostics(JsonNode aCheck,
            @Nullable JsonNode aDoc, String aCoreId, List<StandardRef> aPackageStandards,
            YamlLocations aLocations, List<RuleDiagnostic> aOwn)
    {
        List<RuleDiagnostic> out = new ArrayList<>();
        List<JsonNode> seen = new ArrayList<>();
        for (Leg leg : legsOf(aCheck))
        {
            JsonNode legScope = legScopeOf(leg.node());
            if (legScope == null || seen.contains(legScope))
            {
                continue;
            }
            seen.add(legScope);
            ObjectNode view = aCheck.deepCopy();
            view.set(SCOPE, legScope.deepCopy());
            YamlPath legPath = YamlPath.of(STANDARDS + "/" + leg.authority() + "/" + STANDARDS + "/"
                    + leg.entry() + "/" + SCOPE);
            List<RuleDiagnostic> found = new ArrayList<>();
            try
            {
                JsonNode packaged = packagedRuleNode(assembleNode(view, aDoc), aCoreId);
                RulePackage pkg = RulePackageLoader.loadFromString(
                        packageJson(packaged, aCoreId, aPackageStandards),
                        System.Logger.Level.DEBUG);
                Rule rule = pkg.getRules() == null ? null : pkg.getRules().get(aCoreId);
                if (rule != null)
                {
                    found.addAll(LoadErrorDiagnostics.of(rule, null));
                }
            }
            catch (IOException | RuntimeException e)
            {
                found.add(loadFailure(e, aCoreId, YamlLocations.index("")));
            }
            for (RuleDiagnostic d : found)
            {
                if (aOwn.stream().anyMatch(
                        o -> o.code().equals(d.code()) && o.message().equals(d.message())))
                {
                    continue;
                }
                List<String> segments = d.path() == null ? List.of() : d.path().segments();
                YamlPath path = !segments.isEmpty() && SCOPE.equals(segments.getFirst())
                        ? new YamlPath(
                                concat(legPath.segments(), segments.subList(1, segments.size())))
                        : legPath;
                out.add(new RuleDiagnostic(d.code(), d.severity(), d.message(), path,
                        aLocations.rangeOf(path)));
            }
        }
        return out;
    }


    private static List<String> concat(List<String> aHead, List<String> aTail)
    {
        List<String> out = new ArrayList<>(aHead);
        out.addAll(aTail);
        return out;
    }


    /**
     * The diagnostic of a package that could not be loaded at all. A bind failure names the rule
     * field it died in (Jackson's reference chain, minus the {@code rules.<id>} prefix) and, when
     * the root cause is an {@link ExpressionException} with a position, the character of the
     * authored expression it points at.
     */
    static RuleDiagnostic loadFailure(Exception aFailure, String aCoreId, YamlLocations aLocations)
    {
        YamlPath path = null;
        if (aFailure instanceof JsonMappingException jme)
        {
            List<String> segments = new ArrayList<>();
            for (JsonMappingException.Reference ref : jme.getPath())
            {
                if (ref.getFieldName() != null)
                {
                    segments.add(ref.getFieldName());
                }
                else if (ref.getIndex() >= 0)
                {
                    // a sequence element (Bindings[2]): kept, so the path reaches its expression
                    segments.add(Integer.toString(ref.getIndex()));
                }
            }
            // rules -> <id> -> <field> ...: the authored path starts after the rule's key.
            int idAt = segments.indexOf(aCoreId);
            if (idAt >= 0 && idAt + 1 < segments.size())
            {
                path = new YamlPath(segments.subList(idAt + 1, segments.size()));
            }
        }
        Throwable root = aFailure;
        while (root.getCause() != null && root.getCause() != root)
        {
            root = root.getCause();
        }
        TextRange range = null;
        if (path != null)
        {
            range = aLocations.rangeOf(path);
            if (root instanceof ExpressionException ee && ee.getPosition() >= 0)
            {
                // The expression leaf is `<path>/expression` (a level-keyed Check nests one
                // deeper) — or the path itself when the reference chain already ends there. The
                // value index maps the offset in every scalar style, or answers null and the key's
                // range stands (review 8a-A F1).
                List<String> segs = path.segments();
                YamlPath leaf = !segs.isEmpty() && "expression".equals(segs.getLast()) ? path
                        : path.child("expression");
                YamlLocations.ValueLocation value = aLocations.valueOf(leaf);
                TextRange at = value == null ? null : value.rangeAt(ee.getPosition());
                if (at != null)
                {
                    range = at;
                }
            }
        }
        String message = root == aFailure || root.getMessage() == null
                ? String.valueOf(aFailure.getMessage())
                : root.getMessage();
        return new RuleDiagnostic(
                root instanceof ExpressionException ? EXPRESSION_SYNTAX : "PACKAGE_LOAD",
                Severity.ERROR, "the packaged rule could not be loaded: " + message, path, range);
    }


    private static @Nullable JsonNode readYaml(String aText, String aCode, String aWhat,
            List<RuleDiagnostic> aDiagnostics, Document aDocument)
    {
        try
        {
            return readStrict(aText);
        }
        catch (YamlStrictnessException e)
        {
            JsonLocation loc = e.getLocation();
            TextRange range = loc == null ? null
                    : TextRange.at(loc.getLineNr(), loc.getColumnNr(), e.length());
            aDiagnostics.add(new RuleDiagnostic(e.code(), Severity.ERROR,
                    "the " + aWhat + " file is refused: " + e.getOriginalMessage(),
                    new YamlPath(e.path()), range, aDocument));
            return null;
        }
        catch (JacksonException e)
        {
            JsonLocation loc = e.getLocation();
            TextRange range = loc == null ? null
                    : TextRange.at(loc.getLineNr(), loc.getColumnNr(), 1);
            aDiagnostics.add(new RuleDiagnostic(aCode, Severity.ERROR,
                    "the " + aWhat + " file is not valid YAML: " + e.getOriginalMessage(), null,
                    range, aDocument));
            return null;
        }
    }


    /**
     * The docs sidecar, read as the corpus reads it: one document, and its {@code Core} naming this
     * rule — the corpus joins a sidecar to the rule its {@code Core} names, so a mismatch would
     * carry these citations elsewhere (editor note, review 8a-A).
     */
    private static @Nullable JsonNode readDoc(@Nullable String aDocYaml, String aCoreId,
            List<RuleDiagnostic> aDiagnostics)
    {
        if (aDocYaml == null)
        {
            return null;
        }
        YamlLocations docLocations = YamlLocations.index(aDocYaml);
        if (docLocations.secondDocument() != null)
        {
            aDiagnostics.add(multiDocument("docs", docLocations, Document.DOCS));
            return null;
        }
        JsonNode doc = readYaml(aDocYaml, "DOC_YAML_SYNTAX", "docs", aDiagnostics, Document.DOCS);
        if (doc != null && !UNKNOWN_ID.equals(aCoreId))
        {
            String docCore = textOrNull(doc.get("Core"));
            if (!aCoreId.equals(docCore))
            {
                YamlPath core = YamlPath.of("Core");
                aDiagnostics.add(new RuleDiagnostic(DOC_CORE_MISMATCH, Severity.ERROR,
                        "the docs sidecar's Core is "
                                + (docCore == null ? "missing" : "\"" + docCore + "\"")
                                + ", not this rule's " + aCoreId
                                + " — the corpus joins a sidecar to the rule its Core names",
                        core, docLocations.rangeOf(core), Document.DOCS));
            }
        }
        return doc;
    }


    private static RuleDiagnostic multiDocument(String aWhat, YamlLocations aLocations,
            Document aDocument)
    {
        return new RuleDiagnostic(MULTI_DOCUMENT, Severity.ERROR, "the " + aWhat
                + " file holds a second YAML document; only one is read, so everything after"
                + " this marker would be dropped silently — remove it or move it to its own file",
                null, aLocations.secondDocument(), aDocument);
    }

    /**
     * Where and why a {@code Standards} block cannot be joined.
     *
     * @param path
     *            the offending node's path
     * @param message
     *            what is wrong
     */
    record ShapeProblem(YamlPath path, String message)
    {
    }

    /**
     * The first shape in a check's {@code Standards} block that {@link #buildAuthorities} cannot
     * join, or {@code null}: a sequence of authorities, each a mapping with an {@code Organization}
     * and a sequence of standards, each a mapping whose optional {@code References} is a sequence
     * of mappings. An absent (or null) block joins to no authorities, as it always did.
     *
     * @param aCheck
     *            the check node
     * @return the problem, or {@code null}
     */
    static @Nullable ShapeProblem standardsShapeProblem(JsonNode aCheck)
    {
        JsonNode standards = aCheck.get(STANDARDS);
        if (standards == null || standards.isNull())
        {
            return null;
        }
        YamlPath top = YamlPath.of(STANDARDS);
        if (!standards.isArray())
        {
            return new ShapeProblem(top, "Standards must be a sequence of authorities");
        }
        for (int i = 0; i < standards.size(); i++)
        {
            JsonNode authority = standards.get(i);
            YamlPath at = top.child(Integer.toString(i));
            if (!authority.isObject())
            {
                return new ShapeProblem(at, "Standards[" + i + "] must be a mapping with "
                        + ORGANIZATION + " and " + STANDARDS);
            }
            if (!authority.has(ORGANIZATION))
            {
                return new ShapeProblem(at, "Standards[" + i + "] has no " + ORGANIZATION);
            }
            JsonNode stds = authority.get(STANDARDS);
            if (stds == null || !stds.isArray())
            {
                return new ShapeProblem(stds == null ? at : at.child(STANDARDS),
                        "Standards[" + i + "]." + STANDARDS + " must be a sequence of standards");
            }
            for (int j = 0; j < stds.size(); j++)
            {
                ShapeProblem p = standardShapeProblem(stds.get(j), at.child(STANDARDS),
                        "Standards[" + i + "].Standards[" + j + "]", j);
                if (p != null)
                {
                    return p;
                }
            }
        }
        return legScopeConflict(aCheck);
    }


    /**
     * The second of two {@code Standards} entries that name one package with different effective
     * scopes (each its leg {@code Scope}, else the rule's), or {@code null}: a package holds one
     * variant per id, so it can carry only one {@code Scope}.
     */
    private static @Nullable ShapeProblem legScopeConflict(JsonNode aCheck)
    {
        Map<StandardVersion, Leg> first = new HashMap<>();
        for (Leg leg : legsOf(aCheck))
        {
            if (leg.pkg() == null)
            {
                continue;
            }
            Leg earlier = first.putIfAbsent(leg.pkg(), leg);
            if (earlier != null && !Objects.equals(effectiveScope(aCheck, earlier),
                    effectiveScope(aCheck, leg)))
            {
                YamlPath at = YamlPath.of(
                        STANDARDS + "/" + leg.authority() + "/" + STANDARDS + "/" + leg.entry());
                return new ShapeProblem(legScopeOf(leg.node()) != null ? at.child(SCOPE) : at,
                        "Standards[" + leg.authority() + "].Standards[" + leg.entry()
                                + "] names the package (" + leg.pkg().name() + ", "
                                + leg.pkg().version() + ") with another Scope than Standards["
                                + earlier.authority() + "].Standards[" + earlier.entry()
                                + "] — one package carries one Scope");
            }
        }
        return null;
    }


    /** A leg's effective scope: its own {@code Scope}, else the rule's (null when neither). */
    private static @Nullable JsonNode effectiveScope(JsonNode aCheck, Leg aLeg)
    {
        JsonNode own = legScopeOf(aLeg.node());
        return own != null ? own : aCheck.get(SCOPE);
    }


    /**
     * A {@code Standards} entry's own {@code Scope}, or {@code null} when it carries none. A key
     * written without a value ({@code Scope:} or {@code Scope: ~}, the empty leaf a template-born
     * rule keeps until it is filled or stripped) is <b>absent</b>, as every other empty template
     * field is: it replaces nothing and blocks nothing (RV-SYNC3 item 5, FX-TPL — an empty leg
     * {@code Scope} raised {@link #STANDARDS_SHAPE}, which stopped the editor's analysis before
     * every per-field load error, a broken {@code Check} included). Any other non-mapping value is
     * still a shape error ({@link #standardShapeProblem}).
     */
    private static @Nullable JsonNode legScopeOf(JsonNode aStd)
    {
        JsonNode own = aStd.get(SCOPE);
        return own == null || own.isNull() ? null : own;
    }

    /**
     * One {@code Standards[authority].Standards[entry]} mapping, with the package it names
     * ({@code null} for a half-specified entry, as {@link #standardsOf} drops it).
     */
    private record Leg(int authority, int entry, JsonNode node, @Nullable StandardVersion pkg)
    {
    }

    /** Every mapping entry of the check's {@code Standards} block, in authored order. */
    private static List<Leg> legsOf(JsonNode aCheck)
    {
        List<Leg> out = new ArrayList<>();
        JsonNode standards = aCheck.get(STANDARDS);
        if (standards == null || !standards.isArray())
        {
            return out;
        }
        for (int a = 0; a < standards.size(); a++)
        {
            JsonNode stds = standards.get(a).get(STANDARDS);
            if (stds == null || !stds.isArray())
            {
                continue;
            }
            for (int e = 0; e < stds.size(); e++)
            {
                JsonNode std = stds.get(e);
                if (!std.isObject())
                {
                    continue;
                }
                String name = textOrNull(std.get("Name"));
                String version = textOrNull(std.get("Version"));
                String standard = name == null ? null
                        : TigLegPackages.packageStandard(name, textOrNull(std.get(SUBSTANDARD)));
                out.add(new Leg(a, e, std, standard == null || version == null ? null
                        : new StandardVersion(standard, version)));
            }
        }
        return out;
    }


    /**
     * True when at least one {@code Standards} entry carries its own {@code Scope} (an empty one is
     * none, {@link #legScopeOf}) — the rule then has one node per package
     * ({@link #rebuildRule(JsonNode, JsonNode, String, String)}).
     *
     * @param aCheck
     *            the check node
     * @return whether a leg {@code Scope} is authored
     */
    public static boolean hasLegScope(JsonNode aCheck)
    {
        for (Leg leg : legsOf(aCheck))
        {
            if (legScopeOf(leg.node()) != null)
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The {@code Scope} the rule carries in the package {@code (aName, aVersion)}: the own
     * {@code Scope} of the {@code Standards} entry naming that package (a TIG binding names its
     * leg's {@code TIG-<LEG>}, as {@link #standardsOf}), else the rule's {@code Scope}.
     *
     * @param aCheck
     *            the check node, of a valid shape ({@link #standardsShapeProblem} is {@code null})
     * @param aName
     *            the package's standard name
     * @param aVersion
     *            the package's version
     * @return the scope node, or {@code null} when the rule carries none
     * @throws IllegalArgumentException
     *             when the rule is no member of that package
     */
    public static @Nullable JsonNode scopeOf(JsonNode aCheck, String aName, String aVersion)
    {
        StandardVersion pkg = new StandardVersion(aName, aVersion);
        for (Leg leg : legsOf(aCheck))
        {
            if (pkg.equals(leg.pkg()))
            {
                return effectiveScope(aCheck, leg);
            }
        }
        throw new IllegalArgumentException(
                "Rule " + aCheck.path("Core").path("Id").asText(UNKNOWN_ID)
                        + " is no member of the package (" + aName + ", " + aVersion + ")");
    }


    /** The check as the package {@code (aName, aVersion)} carries it: its {@link #scopeOf}. */
    private static ObjectNode packageView(JsonNode aCheck, String aName, String aVersion)
    {
        JsonNode scope = scopeOf(aCheck, aName, aVersion);
        ObjectNode view = aCheck.deepCopy();
        if (scope == null)
        {
            view.remove(SCOPE);
        }
        else
        {
            view.set(SCOPE, scope.deepCopy());
        }
        return view;
    }


    private static @Nullable ShapeProblem standardShapeProblem(JsonNode aStd, YamlPath aParent,
            String aLabel, int aIndex)
    {
        YamlPath at = aParent.child(Integer.toString(aIndex));
        if (!aStd.isObject())
        {
            return new ShapeProblem(at, aLabel + " must be a mapping");
        }
        JsonNode legScope = legScopeOf(aStd);
        if (legScope != null && !legScope.isObject())
        {
            return new ShapeProblem(at.child(SCOPE), aLabel + "." + SCOPE
                    + " must be a mapping — the leg's own Scope; omit it to use the rule's");
        }
        JsonNode refs = aStd.get(REFERENCES);
        if (refs == null || refs.isNull())
        {
            return null;
        }
        if (!refs.isArray())
        {
            return new ShapeProblem(at.child(REFERENCES),
                    aLabel + "." + REFERENCES + " must be a sequence");
        }
        for (int k = 0; k < refs.size(); k++)
        {
            if (!refs.get(k).isObject())
            {
                return new ShapeProblem(at.child(REFERENCES).child(Integer.toString(k)),
                        aLabel + "." + REFERENCES + "[" + k + "] must be a mapping");
            }
        }
        return null;
    }


    /** {@link #standardsShapeProblem} as the corpus gate's loud refusal. */
    private static void requireStandardsShape(JsonNode aCheck)
    {
        ShapeProblem p = standardsShapeProblem(aCheck);
        if (p != null)
        {
            throw new IllegalStateException(
                    "Rule " + aCheck.path("Core").path("Id").asText(UNKNOWN_ID) + ": " + p.message()
                            + " (at " + p.path() + ")");
        }
    }


    /**
     * The package document the engine loads for one rule: {@code {"standards": […], "rules": {<id>:
     * <packaged rule>}}}, serialised exactly as a corpus package is (indented, trailing newline).
     *
     * @param aPackagedRule
     *            the released rule node
     * @param aCoreId
     *            its {@code Core.Id}
     * @param aPackageStandards
     *            the package's declared standards; an empty list declares nothing
     * @return the JSON text
     */
    public static String packageJson(JsonNode aPackagedRule, String aCoreId,
            List<StandardRef> aPackageStandards)
    {
        ObjectNode rules = JSON.createObjectNode();
        rules.set(aCoreId, aPackagedRule);
        ObjectNode pkg = JSON.createObjectNode();
        if (!aPackageStandards.isEmpty())
        {
            pkg.set("standards", standardsJson(aPackageStandards));
        }
        pkg.set("rules", rules);
        try
        {
            return serialize(pkg);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException("cannot serialise the package of " + aCoreId, e);
        }
    }

    // ---- the corpus generator's building blocks ------------------------------------------


    /** True when the check declares {@code Executability: "Not Executable"}. */
    public static boolean isParked(JsonNode aCheck)
    {
        return NOT_EXECUTABLE.equals(textOrNull(aCheck.get("Executability")));
    }


    /**
     * Rebuilds a rule node: check fields minus {@code Standards}, plus the rejoined
     * {@code Authorities}, after the {@code Sensitivity} derive-and-validate gate.
     *
     * @param aCheck
     *            the check node
     * @param aDoc
     *            the docs sidecar node, or {@code null}
     * @return the canonical rule node
     * @throws IllegalStateException
     *             when the {@code Standards} block has a shape the join cannot read
     *             ({@link #standardsShapeProblem}), or {@code Sensitivity} is absent and cannot be
     *             derived — a silent omission would ship an unloadable rule
     */
    public static ObjectNode rebuildRule(JsonNode aCheck, @Nullable JsonNode aDoc)
    {
        requireStandardsShape(aCheck);
        if (hasLegScope(aCheck))
        {
            throw new IllegalStateException("Rule "
                    + aCheck.path("Core").path("Id").asText(UNKNOWN_ID)
                    + ": a Standards entry carries its own Scope, so the rule"
                    + " has one node per package — assemble it with rebuildRule(check, doc, name,"
                    + " version); this package-blind form would ship the rule's Scope everywhere");
        }
        requireDerivableSensitivity(aCheck);
        return assembleNode(aCheck, aDoc);
    }


    /**
     * {@link #rebuildRule(JsonNode, JsonNode)} as the package {@code (aName, aVersion)} carries the
     * rule: its {@code Scope} is {@link #scopeOf} that package — a leg's own {@code Scope} where
     * the entry naming the package carries one. The corpus assembly calls this once per package.
     *
     * @param aCheck
     *            the check node
     * @param aDoc
     *            the docs sidecar node, or {@code null}
     * @param aName
     *            the package's standard name (a TIG leg's {@code TIG-<LEG>})
     * @param aVersion
     *            the package's version
     * @return the canonical rule node of that package
     * @throws IllegalStateException
     *             as {@link #rebuildRule(JsonNode, JsonNode)}: an unjoinable {@code Standards}
     *             shape (two entries naming one package with different scopes included), or an
     *             underivable {@code Sensitivity}
     * @throws IllegalArgumentException
     *             when the rule is no member of the package
     */
    public static ObjectNode rebuildRule(JsonNode aCheck, @Nullable JsonNode aDoc, String aName,
            String aVersion)
    {
        requireStandardsShape(aCheck);
        ObjectNode view = packageView(aCheck, aName, aVersion);
        requireDerivableSensitivity(view);
        return assembleNode(view, aDoc);
    }


    /** {@link #rebuildRule} without the Sensitivity gate — the node itself. */
    static ObjectNode assembleNode(JsonNode aCheck, @Nullable JsonNode aDoc)
    {
        ObjectNode rule = JSON.createObjectNode();
        JsonNode standards = aCheck.get(STANDARDS);
        rule.set("Authorities",
                buildAuthorities(standards, aDoc == null ? null : aDoc.get(CITATIONS)));
        // ⚑ PROVIDER REQUIREMENTS ARE NO LONGER MATERIALISED (owner ruling 2026-09-08).
        // Requirements.Library / .Define / .Dictionary DOCUMENT a fact the engine computes
        // (ProviderRequirements); they never declare one, and RulePackageLoader's gate R5 says so
        // in terms: "Omitting it is always legal ... the runtime arms read the derivation
        // regardless". They are passed through exactly like Sensitivity: authored ships, absent
        // stays absent.
        for (Map.Entry<String, JsonNode> field : aCheck.properties())
        {
            if (STANDARDS.equals(field.getKey()))
            {
                continue;
            }
            rule.set(field.getKey(), field.getValue().deepCopy());
        }
        return rule;
    }


    /**
     * A build gate wearing a derivation's clothes: verifies the {@code Sensitivity} a source rule
     * omits is derivable. The derived value is discarded — the shipped corpus carries
     * {@code Sensitivity} only where authored, and {@code RulePackageLoader.finishLoad} re-derives
     * the rest via {@code deriveOmittedFields}. A no-op for a check that authors the field.
     *
     * @param aCheck
     *            the check node
     * @throws IllegalStateException
     *             when the rule body gives no basis for the value
     */
    public static void requireDerivableSensitivity(JsonNode aCheck)
    {
        if (aCheck.hasNonNull("Sensitivity"))
        {
            return;
        }
        Rule rule;
        try
        {
            rule = LENIENT.treeToValue(aCheck, Rule.class);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException(
                    "cannot bind rule for derivation: " + aCheck.get("Core"), e);
        }
        // Materialise the Bindings before deriving — an external binder must run this itself
        // (RulePackageLoader.normalizeOperations javadoc); without it the classifier derives over
        // a rule with no operations and the gate would judge a different rule than ships.
        RulePackageLoader.materialiseBindings(rule);
        String coreId = aCheck.path("Core").path("Id").asText(UNKNOWN_ID);
        RuleClassifier.Derived<Sensitivity> sensitivity = RuleClassifier.deriveSensitivity(rule);
        if (sensitivity.confidence() == RuleClassifier.Confidence.NONE)
        {
            throw new IllegalStateException("Rule " + coreId + ": Sensitivity is absent and cannot"
                    + " be derived (" + sensitivity.rationale() + ") — author it explicitly");
        }
    }


    /**
     * The released shape of one canonical rule node: the carry-through conversion and
     * {@link ReleaseShapeTrimmer}, run through the same package-level passes the generator runs, so
     * the result is byte-equal to the rule's entry in a generated package.
     *
     * @param aCanonical
     *            the node {@link #rebuildRule} produced
     * @param aCoreId
     *            the rule's id (the key it sits under)
     * @return the released node
     */
    public static JsonNode packagedRuleNode(ObjectNode aCanonical, String aCoreId)
    {
        ObjectNode rules = JSON.createObjectNode();
        rules.set(aCoreId, aCanonical);
        ObjectNode root = JSON.createObjectNode();
        root.set("rules", rules);
        JsonNode converted = RulePackageConverter.convertPackageNode(root,
                new RulePackageConverter.ConversionReport());
        JsonNode released = converted == null ? null : ReleaseShapeTrimmer.trim(converted);
        JsonNode node = released == null ? null : released.path("rules").get(aCoreId);
        if (node == null)
        {
            throw new IllegalStateException("release shaping lost rule " + aCoreId);
        }
        return node;
    }


    /**
     * Re-joins citations onto the {@code Standards} tree, producing the legacy {@code Authorities}.
     *
     * @param aStandards
     *            the check's {@code Standards} block (an {@code Authorities}-shaped array)
     * @param aCitations
     *            the sidecar's {@code Citations} map, keyed by {@link #referenceKeys}
     * @return the {@code Authorities} array
     */
    public static ArrayNode buildAuthorities(@Nullable JsonNode aStandards,
            @Nullable JsonNode aCitations)
    {
        ArrayNode out = JSON.createArrayNode();
        if (aStandards == null || !aStandards.isArray())
        {
            return out;
        }
        List<String> keys = referenceKeys(aStandards);
        int idx = 0;
        for (JsonNode authority : aStandards)
        {
            ObjectNode a = JSON.createObjectNode();
            a.set("Organization", authority.get("Organization").deepCopy());
            ArrayNode stds = JSON.createArrayNode();
            for (JsonNode std : authority.get(STANDARDS))
            {
                ObjectNode s = JSON.createObjectNode();
                for (Map.Entry<String, JsonNode> f : ((ObjectNode) std).properties())
                {
                    // a leg's own Scope is the package's rule Scope, never an Authorities field
                    if (!REFERENCES.equals(f.getKey()) && !SCOPE.equals(f.getKey()))
                    {
                        s.set(f.getKey(), f.getValue().deepCopy());
                    }
                }
                ArrayNode refs = JSON.createArrayNode();
                JsonNode refList = std.get(REFERENCES);
                if (refList != null)
                {
                    for (JsonNode ref : refList)
                    {
                        ObjectNode r = (ObjectNode) ref.deepCopy();
                        String key = keys.get(idx++);
                        if (aCitations != null && aCitations.has(key))
                        {
                            r.set(CITATIONS, aCitations.get(key).deepCopy());
                        }
                        refs.add(r);
                    }
                }
                s.set(REFERENCES, refs);
                stds.add(s);
            }
            a.set(STANDARDS, stds);
            out.add(a);
        }
        return out;
    }

    /**
     * A {@code (Name, Version)} a check's {@code Standards} block names — the package tuple: for a
     * TIG binding the name is the leg package's standard {@code TIG-<LEG>} ({@link TigLegPackages},
     * {@code PLAN-engine-tig-standard-runs} PN-C11).
     */
    public record StandardVersion(String name, String version)
    {
    }


    /**
     * One {@code Standards} entry {@link #standardsOf} drops: it lacks a {@code Name}, a
     * {@code Version}, or both — or it is a TIG binding naming no leg in its {@code Substandard}
     * (then both are present; {@code PLAN-engine-tig-standard-runs} TX-D7, TX-G6).
     *
     * @param authority
     *            the index of the authority entry (the outer {@code Standards} list)
     * @param entry
     *            the index of the standard inside that authority's {@code Standards} list
     * @param name
     *            the entry's {@code Name}, or {@code null} when it has none
     * @param version
     *            the entry's {@code Version}, or {@code null} when it has none
     */
    public record IncompleteStandard(int authority, int entry, @Nullable String name,
            @Nullable String version)
    {
    }

    /**
     * The distinct {@code (Name, Version)} pairs a check's {@code Standards} block names — the
     * standard tuples whose packages the rule is a member of (its family gates the rest).
     *
     * <p>
     * ⭐ <b>A TIG binding names its leg's package</b> ({@code PLAN-engine-tig-standard-runs} TX-D7,
     * PN-C11): {@code Name "TIG"}, {@code Substandard "SDTM"}, {@code Version "1.0"} is the pair
     * {@code (TIG-SDTM, 1.0)} — the per-leg package whose one primary {@code tig/1-0/sdtm} gives
     * the run its leg ({@link TigLegPackages}). The {@code Substandard} is consumed here, at
     * packaging: the released rule keeps no {@code Standards}.
     * </p>
     *
     * <p>
     * ⚠ <b>A half-specified entry is dropped silently</b> — one with a {@code Name} and no
     * {@code Version}, the reverse, or a TIG binding naming no leg, is no package tuple. That keeps
     * this method total for the rule editor, which reads it on drafts where a half-typed entry is
     * normal. A caller that must not lose an entry (the corpus packaging) asks
     * {@link #incompleteStandards} for the dropped ones (EL2, catalog G-4; the corpus schema
     * {@code rule-check.schema.json} is the first guard).
     * </p>
     *
     * @param aCheck
     *            the check node
     * @return the pairs in authored order, duplicates kept
     */
    public static List<StandardVersion> standardsOf(JsonNode aCheck)
    {
        List<StandardVersion> out = new ArrayList<>();
        JsonNode standards = aCheck.get(STANDARDS);
        if (standards == null)
        {
            return out;
        }
        for (JsonNode authority : standards)
        {
            JsonNode stds = authority.get(STANDARDS);
            if (stds == null)
            {
                continue;
            }
            for (JsonNode std : stds)
            {
                String name = textOrNull(std.get("Name"));
                String version = textOrNull(std.get("Version"));
                String standard = name == null ? null
                        : TigLegPackages.packageStandard(name, textOrNull(std.get(SUBSTANDARD)));
                if (standard != null && version != null)
                {
                    out.add(new StandardVersion(standard, version));
                }
            }
        }
        return out;
    }


    /**
     * Every {@code Standards} entry {@link #standardsOf} drops — a {@code Name} without a
     * {@code Version}, a {@code Version} without a {@code Name}, neither, or a TIG binding whose
     * {@code Substandard} names no TIG leg — in authored order.
     *
     * @param aCheck
     *            the check node
     * @return the dropped entries; empty when every entry is complete
     */
    public static List<IncompleteStandard> incompleteStandards(JsonNode aCheck)
    {
        List<IncompleteStandard> out = new ArrayList<>();
        JsonNode standards = aCheck.get(STANDARDS);
        if (standards == null)
        {
            return out;
        }
        int a = 0;
        for (JsonNode authority : standards)
        {
            JsonNode stds = authority.get(STANDARDS);
            if (stds != null)
            {
                int e = 0;
                for (JsonNode std : stds)
                {
                    String name = textOrNull(std.get("Name"));
                    String version = textOrNull(std.get("Version"));
                    if (name == null || version == null || TigLegPackages.packageStandard(name,
                            textOrNull(std.get(SUBSTANDARD))) == null)
                    {
                        out.add(new IncompleteStandard(a, e, name, version));
                    }
                    e++;
                }
            }
            a++;
        }
        return out;
    }


    /**
     * True iff the check's {@code Standards} block names the given package {@code (name, version)}
     * — a TIG rule only its leg's {@code TIG-<LEG>} package ({@link #standardsOf}).
     */
    public static boolean belongs(JsonNode aCheck, String aName, String aVersion)
    {
        for (StandardVersion sv : standardsOf(aCheck))
        {
            if (aName.equals(sv.name()) && aVersion.equals(sv.version()))
            {
                return true;
            }
        }
        return false;
    }

    // ---- reference keys (shared with the docs sidecar) ------------------------------------

    /** One {@code Reference} of an {@code Authorities} tree, under its stable locator key. */
    public record RefCitations(String key, @Nullable JsonNode citations)
    {
    }

    /**
     * The ordered reference locator keys of an {@code Authorities}/{@code Standards} tree, used to
     * re-join doc citations: the keys are identical whether or not the {@code Citations} are
     * present, since the key derives only from organization / standard / rule-identifier.
     *
     * @param aTree
     *            an {@code Authorities}-shaped array (the check file's {@code Standards} block)
     * @return the reference keys in stable walk order
     */
    public static List<String> referenceKeys(@Nullable JsonNode aTree)
    {
        List<String> keys = new ArrayList<>();
        for (RefCitations rc : walkReferences(aTree))
        {
            keys.add(rc.key());
        }
        return keys;
    }


    /**
     * Walks every {@code Reference} of an {@code Authorities} tree in stable order, yielding a
     * deterministic locator key. The key is content-derived (organization, standard,
     * rule-identifier) with a positional {@code #n} tiebreak for the rare duplicate.
     *
     * @param aAuthorities
     *            the tree
     * @return one entry per reference
     */
    public static List<RefCitations> walkReferences(@Nullable JsonNode aAuthorities)
    {
        List<RefCitations> out = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        if (aAuthorities == null || !aAuthorities.isArray())
        {
            return out;
        }
        for (JsonNode authority : aAuthorities)
        {
            String org = refText(authority.get("Organization"));
            JsonNode stds = authority.get(STANDARDS);
            if (stds == null)
            {
                continue;
            }
            for (JsonNode std : stds)
            {
                JsonNode refList = std.get(REFERENCES);
                if (refList == null)
                {
                    continue;
                }
                for (JsonNode ref : refList)
                {
                    JsonNode rid = ref.get("Rule_Identifier");
                    String base = String.join("|", org, refText(std.get("Name")),
                            refText(std.get("Version")), refText(std.get(SUBSTANDARD)),
                            rid == null ? "" : refText(rid.get("Id")),
                            rid == null ? "" : refText(rid.get("Version")));
                    int n = seen.merge(base, 1, Integer::sum) - 1;
                    String key = n == 0 ? base : base + "#" + n;
                    out.add(new RefCitations(key, ref.get(CITATIONS)));
                }
            }
        }
        return out;
    }

    // ---- serialisation ------------------------------------------------------------------


    /**
     * Serialises declared standards to the array a package file carries.
     *
     * @param aRefs
     *            the declared standards
     * @return the JSON array node
     */
    public static ArrayNode standardsJson(List<StandardRef> aRefs)
    {
        return JSON.valueToTree(aRefs);
    }


    /**
     * Canonical package serialisation: indented JSON plus a trailing LF.
     *
     * @param aPackage
     *            the package root
     * @return the text
     * @throws JsonProcessingException
     *             on a serialisation failure
     */
    public static String serialize(ObjectNode aPackage) throws JsonProcessingException
    {
        return JSON.writeValueAsString(aPackage) + "\n";
    }


    /**
     * The YAML reader the corpus tools share — strict about a second document, a duplicate key and
     * an alias, as {@link #assemble} is.
     *
     * @throws JsonProcessingException
     *             on a syntax error, a second document, or a {@link YamlStrictnessException}
     */
    public static JsonNode readYamlTree(String aText) throws JsonProcessingException
    {
        return readStrict(aText);
    }


    /**
     * {@link #YAML_TREE} over {@link StrictYamlParser}. A document with no content (empty, or only
     * comments) is {@link MissingNode}, as {@code YAML_TREE.readTree(String)} answers it: reading
     * from a parser answers {@code null} instead, which would let an empty check assemble without a
     * diagnostic and hand {@code null} to the corpus tools (RV-O12-H1).
     */
    private static JsonNode readStrict(String aText) throws JsonProcessingException
    {
        try (StrictYamlParser strict = new StrictYamlParser(YAML_FACTORY.createParser(aText),
                aText))
        {
            JsonNode tree = YAML_TREE.readTree(strict);
            return tree == null ? MissingNode.getInstance() : tree;
        }
        catch (JsonProcessingException e)
        {
            throw e; // a syntax error or a YamlStrictnessException, as it is
        }
        catch (IOException e)
        {
            // a String source does no I/O; ObjectReader.readTree(String) wraps the same way
            throw JsonMappingException.fromUnexpectedIOE(e);
        }
    }


    /** The text of a node, or {@code null} for a missing or explicitly-null node. */
    public static @Nullable String textOrNull(@Nullable JsonNode aNode)
    {
        return aNode == null || aNode.isNull() || aNode.isMissingNode() ? null : aNode.asText();
    }


    /** Empty string for a missing or explicitly-null node, so a key never contains "null". */
    private static String refText(@Nullable JsonNode aNode)
    {
        return aNode == null || aNode.isNull() ? "" : aNode.asText();
    }
}
