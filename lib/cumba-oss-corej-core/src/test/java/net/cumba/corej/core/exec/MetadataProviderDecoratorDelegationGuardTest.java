package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Fix #368 / Fix #369 — a {@link MetadataProvider} <b>decorator</b> must delegate every capability
 * method, and must be seen to do it.
 *
 * <h2>Why this test exists</h2>
 *
 * <p>
 * {@code supportsStructureKeyedVariables()}, {@code getRequiredVariablesForStructure(..)},
 * {@code getExpectedVariablesForStructure(..)}, {@code isLibraryUnavailable()},
 * {@code getDefineVersion()} and {@code declaredStructureKeyedProducts()} are interface
 * {@code default} methods whose defaults mean <em>"I cannot answer"</em> / <em>"nothing is
 * wrong"</em>. That is right for a leaf implementation and <b>silently wrong</b> for a decorator: a
 * wrapper that forgets to delegate answers on behalf of a provider it is not entitled to speak for,
 * and the engine acts on the wrong answer. For the Fix #368 trio, the {@code required_variables()}
 * reader ({@code OperationExecutor} when Fix #368 landed) falls back to the domain-keyed lookup Fix
 * #368 removed and every ADaM {@code required_variables()} rule goes green again. For Fix #369's
 * {@code isLibraryUnavailable()}, a wrapper reports "library fine" on behalf of a provider whose
 * Library fetch threw and the degraded SKIP simply does not happen. In both cases: no exception, no
 * SKIP, no log line anywhere.
 * </p>
 *
 * <p>
 * ⚠⚠ <b>This is not hypothetical.</b> It happened during Fix #368 itself. The engine change was
 * complete and its own unit tests passed, yet an end-to-end run was byte-identical to the broken
 * baseline, because {@code CompanionDomainsProvider} — which wraps the run provider on every
 * validation — inherited the three defaults. Nothing failed; the fix simply had no effect. Only
 * re-running the original experiment caught it. A test that asserts the mechanism works on a leaf
 * provider cannot see this class of defect, which is why the guard is structural.
 * </p>
 *
 * <h2>Why source text, and not reflection (review finding F4)</h2>
 *
 * <p>
 * A <b>behavioural</b> guard — construct every decorator over a recording delegate, invoke each
 * capability method, assert the delegate saw the same call with the same arguments — is strictly
 * harder to fool than any text scan, and it was the first thing tried. It cannot be written
 * <em>here</em> over the whole population: {@code MapBackedLibraryMetadataProvider} lives in the
 * ruletest module, which <em>depends on</em> this module, so it is not on this module's test
 * classpath and cannot be. Loading it out of a sibling module's {@code target/test-classes} would
 * make the guard pass vacuously whenever that module happened not to be built — the exact failure
 * mode this rewrite exists to remove.
 * </p>
 *
 * <p>
 * ⚠ That reason is narrower here than it was in the coreJ monorepo, where two of the four
 * decorators were out of reach; in this repository both decorators
 * ({@code CompanionDomainsProvider}, {@code DefineXmlMetadataProvider}) sit in this module's own
 * {@code src/main} and would load fine. The scan is kept for a second reason that has not narrowed:
 * it derives the <b>population</b> from the tree, and the population is what {@link #PINNED} and
 * every floor below rest on — a decorator nobody remembered to instantiate would simply not be
 * checked, which is this file's own disease. So the instrument is a source scan, but a
 * <b>parsing</b> one rather than a {@code contains(..)} one: comments and string literals are
 * blanked before anything is matched, the {@code @Override} must be present, the method body is
 * extracted by brace matching, and the body must forward to a delegate field passing <em>every</em>
 * declared parameter through in order.
 * </p>
 *
 * <p>
 * That closes the four evasions the review demonstrated against the previous version, each of which
 * kept it green: an override that drops the subclass argument, a body of {@code return null;}, the
 * override commented out (the signature text still present), and a delegate field the field regex
 * stopped recognising — which made the class invisible to <em>all</em> checks, so the guard ran
 * zero of them and reported success.
 * </p>
 *
 * <h2>Fail loudly, never skip</h2>
 *
 * <p>
 * Every {@code MetadataProvider} implementation the scan finds is classified {@link Role#DECORATOR}
 * or {@link Role#LEAF} and the classification is <b>pinned</b> ({@link #PINNED}). A decorator whose
 * delegate field the scan can no longer see does not quietly become a leaf with nothing to check —
 * it reds, naming the class. The scan also asserts a floor on how many implementations it analysed
 * and how many individual checks it executed, so a refactor that empties the population reds
 * instead of passing.
 * </p>
 */
class MetadataProviderDecoratorDelegationGuardTest
{

    /**
     * The repository root, found by walking up from the module directory until a {@code lib}
     * directory appears beside a {@code pom.xml}.
     *
     * <p>
     * ⚠ The scan is repo-wide, and that width is the whole point. The first version of this guard
     * scanned only this module's {@code src/main/java}. It passed — and the very next thing to
     * break was {@code ScenarioDeclaredScopeProvider}, the .cdt harness's own decorator, which
     * lives in another module's <b>test</b> sources and silently disabled the structure-keyed path
     * for every scenario. A guard that cannot see the decorator that breaks you is decoration.
     * </p>
     */
    private static final Path REPO_ROOT = findRepoRoot();

    /**
     * The source trees scanned: {@code lib}, which in this repo holds the engine and its harnesses.
     *
     * <p>
     * ⚠ The coreJ monorepo also scanned {@code clients} (the CLI / REST / rule-editor front ends).
     * The split moved those to their own repos, which this repo's build never checks out, so the
     * root is gone rather than merely empty. Measured when it was dropped: no client implemented
     * {@code MetadataProvider}, so nothing stops being policed today — but a client that grows one
     * later is outside this guard, and needs its own copy in its own repo.
     * </p>
     *
     * <p>
     * Test sources are scanned too (only {@code *Test.java} is skipped, see
     * {@link #providerSources()}). No decorator lives under {@code src/test/java} in this
     * repository today — the two production-shaped harness components that did, and that are the
     * ones that actually drifted, moved to the rules repository with the rule corpus — but
     * {@code StubMetadataProvider} does, and scanning test sources is what keeps a decorator added
     * there tomorrow from being invisible.
     * </p>
     */
    private static final List<String> SCAN_ROOTS = List.of("lib");

    private static Path findRepoRoot()
    {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null)
        {
            if (Files.isDirectory(dir.resolve("lib")) && Files.isRegularFile(dir.resolve("pom.xml"))
                    && Files.isDirectory(dir.resolve("lib").resolve("cumba-oss-corej-core")))
            {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "repository root not found from " + Path.of("").toAbsolutePath());
    }

    /** What an implementation is: a wrapper that must delegate, or a leaf that need not. */
    private enum Role
    {
        /** Holds another provider and must forward every capability method to it. */
        DECORATOR,
        /** Answers from its own state; the interface defaults are correct for it. */
        LEAF
    }

    /**
     * The pinned classification of every {@link MetadataProvider} implementation in the repository.
     *
     * <p>
     * ⚠⚠ <b>This map is the "fail loudly" half of the guard.</b> Classification is derived from the
     * source (does the class declare a field of provider type?), and the derived value is compared
     * against this pin. A decorator whose delegate field is renamed, retyped
     * ({@code MetadataLibraryProvider}, {@code List<MetadataProvider>}, …), made package-private or
     * given an initialiser used to fall out of the old field regex and take the whole class with
     * it: zero checks ran and the guard was green. Now the derived role flips to {@code LEAF}, the
     * pin disagrees, and the test names the class.
     * </p>
     *
     * <p>
     * When this fails, do not "fix" it by editing the pin. Either the class really did change role,
     * or — far more likely — the scan can no longer see its delegate field; make the field visible
     * (declare it directly in the class body, with a type naming a provider) or extend
     * {@link #delegateFields}.
     * </p>
     */
    private static final Map<String, Role> PINNED = Map.of(//
            // engine, production
            "CompanionDomainsProvider.java", Role.DECORATOR, //
            "DefineXmlMetadataProvider.java", Role.DECORATOR, //
            "MetadataLibraryProvider.java", Role.LEAF, //
            // the .cdt harness (cumba-corej-ruletest main; the decorator moved here from the
            // rules repository's test tree with PLAN-rule-authoring-api phase 3, 2026-10-06)
            "MapBackedLibraryMetadataProvider.java", Role.LEAF, //
            "ScenarioDeclaredScopeProvider.java", Role.DECORATOR, //
            // test doubles
            "StubMetadataProvider.java", Role.LEAF, //
            // fixed variable rows for the finding-key / natural_key_variables tests
            // (PLAN-bugfix-finding-keys-null-role, 2026-11-07)
            "VariableRowsLibrary.java", Role.LEAF);

    /**
     * Floors, so a refactor that empties the population reds instead of passing vacuously.
     *
     * <p>
     * ⚠⚠ <b>These were 8 / 4 in the coreJ monorepo, and the implementations missing here did not
     * disappear — they moved to another repository.</b> {@code CompositeMetadataProvider} and
     * {@code MockLibraryProvider} live in {@code lib/corej-rules/src/test}, which the split places
     * in <b>the rules repository</b>, and this repo's build never checks that repo out.
     * {@code ScenarioDeclaredScopeProvider} went the same way and came BACK on 2026-10-06
     * ({@code PLAN-rule-authoring-api} phase 3 lifted the .cdt harness into
     * {@code cumba-corej-ruletest} main scope), so it is pinned here again and the floors read 6 /
     * 3. Lowering a floor is therefore recording a boundary, not weakening the guard — which is the
     * one thing the message on the failing assertion tells you not to do, so it is spelled out
     * here.
     * </p>
     *
     * <p>
     * ⭐ That obligation is discharged: the rules repository carries its own copy of this guard (at
     * {@code src/test/java/net/cumba/corej/core/rulespec}), pinned over its own two implementations
     * plus its {@code StubMetadataProvider} copy. ⚠ Its ledger and this one are measured over
     * different populations and are <b>supposed</b> to differ — its floors are not this file's, and
     * copying a value across is how a row gets excused by a class the copying repository does not
     * contain.
     * </p>
     */
    private static final int MIN_IMPLEMENTATIONS = 6;

    private static final int MIN_DECORATORS = 3;

    /** The two-arg primary: {@code getXForStructure(String token, List<String> subclasses)}. */
    private static final String TWO_ARG = "(?<![\\w.])%s\\s*\\(\\s*String\\s+(\\w+)\\s*,"
            + "\\s*List<String>\\s+(\\w+)\\s*\\)";

    /** {@code @Nullable String name(String x)} — the declared-class accessor's shape. */
    private static final String STRING_OF_STRING = "(?<![\\w.])String\\s+%s\\s*"
            + "\\(\\s*String\\s+(\\w+)\\s*\\)";

    /** {@code List<String> name()} — the nullary name lists (PLAN-bugfix-engine-define DX). */
    private static final String LIST_OF_STRING_NULLARY = "(?<![\\w.])List<String>\\s+%s\\s*"
            + "\\(\\s*\\)";

    /** {@code List<String> name(String x, String y)}. */
    private static final String LIST_OF_TWO_STRINGS = "(?<![\\w.])List<String>\\s+%s\\s*"
            + "\\(\\s*String\\s+(\\w+)\\s*,\\s*String\\s+(\\w+)\\s*\\)";

    /** {@code Map<String, String> name(String x, String y)}. */
    private static final String MAP_OF_TWO_STRINGS = "(?<![\\w.])Map\\s*<\\s*String\\s*,"
            + "\\s*String\\s*>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*,\\s*String\\s+(\\w+)\\s*\\)";

    /** The {@code List<Map<String, String>>} return type, whitespace-tolerant. */
    private static final String LIST_OF_MAPS = "(?<![\\w.])List\\s*<\\s*Map\\s*<\\s*String\\s*,"
            + "\\s*String\\s*>\\s*>";

    /** {@code List<Map<String, String>> name(String x)}. */
    private static final String LIST_OF_MAPS_OF_STRING = LIST_OF_MAPS
            + "\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*\\)";

    /** {@code List<Map<String, String>> name(IDataTable t, DatasetResolver r)}. */
    private static final String LIST_OF_MAPS_OF_TABLE_RESOLVER = LIST_OF_MAPS
            + "\\s+%s\\s*\\(\\s*IDataTable\\s+(\\w+)\\s*,\\s*DatasetResolver\\s+(\\w+)\\s*\\)";

    /**
     * {@code Map<String, String> name(IDataTable t, List<String> s, List<String> c, String d,
     * String v)} — the structure-keyed variable read's shape
     * (PLAN-library-template-label-resolution).
     */
    private static final String MAP_OF_TABLE_LISTS_TWO_STRINGS = "(?<![\\w.])Map\\s*<\\s*String\\s*,"
            + "\\s*String\\s*>\\s+%s\\s*\\(\\s*IDataTable\\s+(\\w+)\\s*,"
            + "\\s*List<String>\\s+(\\w+)\\s*,\\s*List<String>\\s+(\\w+)\\s*,"
            + "\\s*String\\s+(\\w+)\\s*,\\s*String\\s+(\\w+)\\s*\\)";

    /**
     * {@code List<String> name(List<String> s, List<String> c, String d)} — the structure order.
     */
    private static final String LIST_OF_LISTS_STRING = "(?<![\\w.])List<String>\\s+%s\\s*"
            + "\\(\\s*List<String>\\s+(\\w+)\\s*,\\s*List<String>\\s+(\\w+)\\s*,"
            + "\\s*String\\s+(\\w+)\\s*\\)";

    /** {@code List<String> name(String x)} — the declared-subclasses accessor's shape. */
    private static final String LIST_OF_STRING = "(?<![\\w.])List<String>\\s+%s\\s*"
            + "\\(\\s*String\\s+(\\w+)\\s*\\)";

    /**
     * Every {@code MetadataProvider} <b>capability</b> method — a {@code default} whose default
     * value means <em>"I cannot answer"</em> or <em>"nothing is wrong"</em>. Those are exactly the
     * defaults a decorator must never inherit.
     *
     * <p>
     * ⚠ <b>Add to this list whenever such a method is added to the interface</b> — and add the
     * <b>overload</b>, not just the name. It was named {@code STRUCTURE_KEYED_METHODS} and scoped
     * to Fix #368's trio; Fix #369 added {@code isLibraryUnavailable} and renamed it, because a
     * guard that does not grow with the interface passes while the newest method is undelegated —
     * the guard failing at the one job it exists for. Phase 3 of
     * {@code PLAN-metadata-product-selection} made each entry a signature <em>pattern</em> for the
     * same reason: the structure-keyed accessors then had a one-arg convenience beside the two-arg
     * primary, and a name-only guard could not tell them apart. (The one-arg conveniences were
     * retired 2026-09-25 — {@code PLAN-retire-dead-multi-match-lookup} U1 / A27 — but the pattern
     * discipline stays: an overload can come back.)
     * </p>
     *
     * <p>
     * The declaration pattern carries the return type as well as the parameter list. That is what
     * keeps a <em>call</em> inside some other method from being mistaken for a declaration, and its
     * capture groups are the declared parameter names — which the body check then demands to see
     * forwarded, in order.
     * </p>
     */
    private static final List<Capability> CAPABILITY_METHODS = List.of(//
            capability("supportsStructureKeyedVariables()",
                    "(?<![\\w.])boolean\\s+%s\\s*\\(\\s*\\)"),
            capability("isLibraryUnavailable()", "(?<![\\w.])boolean\\s+%s\\s*\\(\\s*\\)"),
            capability("getDefineVersion()", "(?<![\\w.])String\\s+%s\\s*\\(\\s*\\)"),
            // PLAN-engine-gap-define-version-accessor (EGV-D2): the bound define's version. Its
            // default answers the decorator's OWN getDefineVersion(), which for a decorator over
            // DefineXmlMetadataProvider skips the parsed ODM — so define_version() would read the
            // computed missing in every .cdt scenario. DefineXmlMetadataProvider reads the ODM,
            // then forwards to its fallback.
            capability("getBoundDefineVersion()", "(?<![\\w.])String\\s+%s\\s*\\(\\s*\\)"),
            // PLAN-engine-tig-standard-runs P2 (TX-D5): re-added to the interface. A TIG
            // provider's version carries its leg (<v>/<leg>); a decorator inheriting the null
            // default makes the wrapped run read as no family (TigLegs.familyOf), and
            // valid_codelist_dates() / get_codelist_attributes answer from no root.
            capability("getVersion()", "(?<![\\w.])String\\s+%s\\s*\\(\\s*\\)"),
            // Review finding F6: log-only in effect, but the effect is on the Fix #369 SKIP
            // diagnostic, and the two decorators that had not delegated it were the rulespec and
            // .cdt harnesses — i.e. the diagnostic read "declared product(s) <unknown>" in exactly
            // the two places this area gets debugged from.
            capability("declaredStructureKeyedProducts()",
                    "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*\\)"),
            // ⚠⚠ Phase 3 of PLAN-metadata-product-selection: the TWO-ARG accessors carry the
            // dataset's subclass tokens, and a decorator that drops them silently strips the
            // subclass from every structure-keyed lookup: the governing structure is never
            // selected and the answer reverts to the base. These lose an ANSWER, not a log line,
            // so they are the strictest entries here. (Until 2026-09-25 each had a one-arg
            // convenience beside it that delegated with List.of(); those were retired as dead —
            // U1 / A27 — so the two-arg form is now the only one.)
            capability("getRequiredVariablesForStructure(String, List<String>)", TWO_ARG),
            capability("getExpectedVariablesForStructure(String, List<String>)", TWO_ARG),
            // ⛔⛔ Phase 11 finding F6b/F4b — the DECLARED tier (Fix #119), the OLDEST pair on the
            // interface and the last to be added here. Their defaults ("null" / "List.of()") mean
            // "the study metadata declares nothing", so a decorator that inherits them SPEAKS FOR
            // the sponsor's Define-XML def:Class / def:SubClass and says "undeclared".
            //
            // CompanionDomainsProvider inherited both. On the RuleRunner path the loss is usually
            // masked by tier 1 (the define provider answers first), but DatasetRuleResolver has NO
            // define
            // tier: LibraryValidator builds it with the wrapped provider and DatasetRuleResolver
            // reads
            // both accessors straight off it, so the generation-time Scope.Data_Structures /
            // Scope.Subclasses gate silently lost the declaration and reverted to the column
            // heuristic — the rule landed in skippedSourceRules and was never executed, so
            // RuleRunner's correctly-fed gate never got to disagree.
            //
            // ⚠ That this pair was missing for as long as the guard has existed is the same defect
            // this list keeps having: see everyInterfaceDefaultIsClassified(), which now derives
            // the population from the interface so the next one cannot be forgotten.
            capability("getDeclaredDatasetClass(String)", STRING_OF_STRING),
            capability("getDeclaredSubClasses(String)", LIST_OF_STRING),
            // PLAN-corej-engine-gaps-send G-204 (2026-10-24): the define's dataset declaration.
            // The default is `false` — "not declared" — and define_key_variables reads it to tell a
            // declared, keyless dataset (the empty list, a real answer) from one the Define does
            // not know (SKIP). A decorator inheriting it turns the former back into the latter on
            // behalf of the Define it wraps, with nothing red: the PMDA-SD1152 silent_no_keys
            // scenario would simply SKIP again.
            capability("declaresDataset(String)",
                    "(?<![\\w.])boolean\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*\\)"),
            // PLAN-bugfix-engine-leftovers EB2 (EB-Q2 (c), 2026-10-24): the define's
            // ItemGroupDef/@Domain for a dataset. The default is null — "not declared" — and a
            // zero-row / DOMAIN-less split member resolves to its domain through it; a decorator
            // inheriting it turns the member back into an absent domain, with nothing red.
            capability("getDeclaredDatasetDomain(String)", STRING_OF_STRING),
            // Plan 2 R11 — the name-keyed SDTM carry-over lookup. A CAPABILITY, not an inheritable
            // default: the empty default means "this name is published nowhere", which the
            // carry-over rule reads as the NOT-APPLICABLE row and passes silently. A decorator that
            // inherits it therefore turns every carry-over check into a silent pass — the exact
            // shape this guard exists to catch, and indistinguishable from a correct answer.
            capability("getPublishedVariablesByName(String)",
                    "(?<![\\w.])List<PublishedVariable>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*\\)"),
            // ⭐ Re-derived over THIS repository's population (2026-09-08). Both rows below sat in
            // INHERITABLE_DEFAULTS excused as "not delegated by CompositeMetadataProvider" — a
            // class that has never existed here. It lives with the rule corpus in
            // the rules repository, outside SCAN_ROOTS, so the excuse was true THERE and vacuous
            // HERE: it named nothing this scan can reach, and the guard had silently stopped
            // guarding two capability-shaped defaults. Both decorators in this tree do in fact
            // delegate them — CompanionDomainsProvider forwards to `base`;
            // DefineXmlMetadataProvider answers from the ODM and falls back to `fallback` when
            // the ODM declares none.
            //
            // Both defaults return List.of(), i.e. "I cannot answer" wearing the clothes of a
            // real answer: a decorator inheriting getDatasetNames() reports a study containing no
            // datasets, and one inheriting getKeyVariables() reports a domain with no key
            // sequence — which the key-uniqueness checks read as "nothing to check" and pass.
            capability("getKeyVariables(String)", LIST_OF_STRING),
            capability("getDatasetNames()", "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*\\)"),
            // PLAN-library-template-label-resolution, T2 review L1: the structure-keyed variable
            // read and column order — the LIBRARY read's first tier for an ADaM product. Their
            // interface defaults self-delegate to the DOMAIN-keyed forms, which is the whole answer
            // for a domain-keyed provider but, for a decorator over a structure-keyed one, silently
            // answers by member name: empty for every non-ADSL dataset, with nothing red. Filed
            // SELF_DELEGATING until the review; a CAPABILITY in the rules repository's guard from
            // the start. Both decorators here forward them.
            capability(
                    "getVariableMetadata(IDataTable, List<String>, List<String>, String, String)",
                    MAP_OF_TABLE_LISTS_TWO_STRINGS),
            capability("getColumnOrderForStructures(List<String>, List<String>, String)",
                    LIST_OF_LISTS_STRING),
            // PLAN-ct-class-exemption-data-rules §4.2 (review H2): the bound CT's codelists of a
            // QRS
            // class and role, behind ct_class_terms. Its empty default means "no such codelist", so
            // a decorator inheriting it silently turns every class exemption off — the rule fires
            // as if the IG allowed nothing, with nothing red. Every decorator forwards it.
            capability("getCodelistsOfClass(String, String)",
                    "(?<![\\w.])List<(?:[\\w.]+\\.)?ICodeList>\\s+%s\\s*\\(\\s*String\\s+(\\w+)"
                            + "\\s*,\\s*String\\s+(\\w+)\\s*\\)"),
            // PLAN-corej-engine-pack-l-gaps U4 (P8): every codelist of the bound CT, behind
            // pk_unit_terms; its default THROWS (no silent "cannot answer"), so a decorator that
            // inherited it would fail every PK unit read it wraps
            capability("getBoundCtCodelists()",
                    "(?<![\\w.])List<(?:[\\w.]+\\.)?ICodeList>\\s+%s\\s*\\(\\s*\\)"),
            // PLAN-corej-engine-sdtm-increment-gaps G-351: the instrument-keyed lookup. Empty is
            // an answer, so a decorator inheriting it silently turns every instrument rule off.
            capability("getCodelistsOfInstrument(String, String, String)",
                    "(?<![\\w.])List<(?:[\\w.]+\\.)?ICodeList>\\s+%s\\s*\\(\\s*String\\s+(\\w+)"
                            + "\\s*,\\s*String\\s+(\\w+)\\s*,\\s*String\\s+(\\w+)\\s*\\)"),
            // G-400: the model qualifier label. The default is UNSERVABLE (a SKIP), so an
            // inheriting decorator would SKIP every FA label rule its base could answer.
            capability("getModelQualifierLabel(String)",
                    "(?<![\\w.])(?:[\\w.]+\\.)?QualifierLabel\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*\\)"),
            // PLAN-engine-model-qualifier-fragment G-414: its reverse, the same default
            // (UNSERVABLE), so an inheriting decorator would SKIP every converse FA rule.
            capability("getModelQualifierName(String)",
                    "(?<![\\w.])(?:[\\w.]+\\.)?QualifierName\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*\\)"),
            // G-350 (U2-20): the codetable answer. The default is NO_LOOKUP (a SKIP), so an
            // inheriting decorator would SKIP every codetable rule its base could answer.
            capability("getCodetableTerms(String, String, List<String>, CodetableRole)",
                    "(?<![\\w.])(?:[\\w.]+\\.)?CodetableAnswer\\s+%s\\s*\\(\\s*String\\s+(\\w+)"
                            + "\\s*,\\s*String\\s+(\\w+)\\s*,\\s*List<String>\\s+(\\w+)\\s*,"
                            + "\\s*(?:[\\w.]+\\.)?CodetableRole\\s+(\\w+)\\s*\\)"),
            // PLAN-feature-store-iso3166-countries ISO-D7: the reference-list answer. The default
            // is NO_STORE (a SKIP), so an inheriting decorator would SKIP every reference_terms
            // rule
            // its base could answer.
            capability("getReferenceTerms(String)",
                    "(?<![\\w.])(?:[\\w.]+\\.)?ReferenceTermsAnswer\\s+%s\\s*\\(\\s*String\\s+(\\w+)"
                            + "\\s*\\)"),
            // PLAN-bugfix-engine-define DX (BD5 (a)): the 13 Library-flavoured accessors the
            // ledger below carried as NOT_YET_ENFORCED until 2026-10-16. Each default answers a
            // constant "unknown" (null / empty), so a decorator inheriting one speaks for a
            // fallback that may hold the answer — the getCodelistCodeMap row was the measured
            // LIVE gap (MetadataLibraryProvider implements it). All three decorators forward them.
            capability("getDatasetClass(String)", STRING_OF_STRING),
            capability("getCodelistCodeMap(String, String)", MAP_OF_TWO_STRINGS),
            capability("getStandardVariableNames()", LIST_OF_STRING_NULLARY),
            capability("getStandardDatasetNames()", LIST_OF_STRING_NULLARY),
            capability("getPublishedCtPackages()", LIST_OF_STRING_NULLARY),
            capability("getCodelistAttribute(String, String)", LIST_OF_TWO_STRINGS),
            capability("getModelVariables(String)", LIST_OF_MAPS_OF_STRING),
            capability("getModelVariablesForClass(String)", LIST_OF_MAPS_OF_STRING),
            capability("getCodelist(String)",
                    "(?<![\\w.])(?:java\\.util\\.)?Optional<(?:[\\w.]+\\.)?ICodeList>\\s+%s\\s*"
                            + "\\(\\s*String\\s+(\\w+)\\s*\\)"),
            // G-516 (PLAN-corej-engine-pack-l-gaps §10.1 M-b): the by-name extensibility of a
            // codelist union; its default THROWS (no silent "cannot answer"), so a decorator that
            // inherited it would fail every codelist_terms(…, returntype="extensible") it wraps
            capability("isCodelistListExtensible(List<String>)",
                    "(?<![\\w.])(?:java\\.util\\.)?Optional<Boolean>\\s+%s\\s*"
                            + "\\(\\s*List<String>\\s+(\\w+)\\s*\\)"),
            capability("getStandardModelVariables(IDataTable, DatasetResolver)",
                    "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*IDataTable\\s+(\\w+)\\s*,"
                            + "\\s*DatasetResolver\\s+(\\w+)\\s*\\)"),
            capability("getStandardModelVariablesDetailed(IDataTable, DatasetResolver)",
                    LIST_OF_MAPS_OF_TABLE_RESOLVER),
            capability("getStandardVariablesDetailed(IDataTable, DatasetResolver)",
                    LIST_OF_MAPS_OF_TABLE_RESOLVER),
            capability("getStandardModelVariablesForClass(IDataTable, DatasetResolver, String)",
                    LIST_OF_MAPS + "\\s+%s\\s*\\(\\s*IDataTable\\s+(\\w+)\\s*,"
                            + "\\s*DatasetResolver\\s+(\\w+)\\s*,\\s*String\\s+(\\w+)\\s*\\)"),
            // PLAN-corej-engine-cdash-metadata C-8 / C-8b: CE-Q1's IG fields by core (the default
            // re-derives the answer from the decorator's own reads, bypassing the base's override)
            // and the per-call refusal, whose default "refuses nothing" would let a decorator
            // answer, for a CDASH provider, the core obligations it refuses.
            capability("getColumnOrderOfCores(String, Set<String>)",
                    "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*,"
                            + "\\s*Set<String>\\s+(\\w+)\\s*\\)"),
            capability("libraryReadRefusal(LibraryRead, String)",
                    "(?<![\\w.])String\\s+%s\\s*\\(\\s*(?:[\\w.]+\\.)?LibraryRead\\s+(\\w+)"
                            + "\\s*,\\s*String\\s+(\\w+)\\s*\\)"),
            // PLAN-corej-engine-cdash-scenarios DS-D3: the bound CDASH IG's scenario roster, whose
            // default NONE would hide a CDASH provider's roster and SKIP every scenario-scoped rule
            capability("cdashScenarioRoster()",
                    "(?<![\\w.])(?:[\\w.]+\\.)?CdashScenarioRoster\\s+%s\\s*\\(\\s*\\)"),
            // PLAN-corej-engine-pack-l-gaps G-513 (P3): the bound CDASH Model, whose default NONE
            // would hide a CDASH provider's Model and SKIP every cdash_model_* read
            capability("cdashModel()", "(?<![\\w.])(?:[\\w.]+\\.)?CdashModel\\s+%s\\s*\\(\\s*\\)"),
            // DS-D14: the placed forms of the field-list and variable reads, whose defaults ignore
            // the placement and would SKIP a placed scenario-only CDASH data set's reads
            capability("libraryReadRefusal(LibraryRead, String, CdashPlacement)",
                    "(?<![\\w.])String\\s+%s\\s*\\(\\s*(?:[\\w.]+\\.)?LibraryRead\\s+(\\w+)"
                            + "\\s*,\\s*String\\s+(\\w+)\\s*,\\s*(?:[\\w.]+\\.)?CdashPlacement\\s+(\\w+)\\s*\\)"),
            capability("getColumnOrder(String, CdashPlacement)",
                    "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*,"
                            + "\\s*(?:[\\w.]+\\.)?CdashPlacement\\s+(\\w+)\\s*\\)"),
            capability("getColumnOrderOfCores(String, Set<String>, CdashPlacement)",
                    "(?<![\\w.])List<String>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*,"
                            + "\\s*Set<String>\\s+(\\w+)\\s*,\\s*(?:[\\w.]+\\.)?CdashPlacement\\s+(\\w+)\\s*\\)"),
            capability("getVariableMetadata(String, String, CdashPlacement)",
                    "(?<![\\w.])Map<String,\\s*String>\\s+%s\\s*\\(\\s*String\\s+(\\w+)\\s*,"
                            + "\\s*String\\s+(\\w+)\\s*,\\s*(?:[\\w.]+\\.)?CdashPlacement\\s+(\\w+)\\s*\\)"));

    /**
     * Floor on the capability set itself, so an accidental deletion reds.
     *
     * <p>
     * ⚠ Exact equality despite the name, and this repository's own number — the sibling ledgers in
     * the rules repository and in this repository's twin are measured over different populations
     * and carry different values on purpose. Never copy one across.
     * </p>
     */
    private static final int MIN_CAPABILITIES = 46;

    /** Floor on the interface's own default count, so a truncated parse cannot pass. */
    private static final int MIN_INTERFACE_DEFAULTS = 33;

    /** Why a {@code default} is allowed to be inherited by a decorator. */
    private enum Why
    {
        /**
         * The interface's own body forwards to another form of the same accessor, so an inheriting
         * decorator still ends up in its own override of that other form. Overriding these
         * separately is actively wrong — it is how the subclass axis got stripped in Phase 3.
         */
        SELF_DELEGATING,
        /**
         * ⚠ Same "I cannot answer" shape as a {@link Capability}, and <b>not</b> established as
         * safe — merely not enforced yet. Promoting it today would red decorators this change does
         * not own, so the decision is recorded here rather than made silently. ⚠ The note must name
         * a class that EXISTS in this repository's population and say why it does not delegate; a
         * note naming an absent class excuses the row against nothing and the guard silently stops
         * guarding the method. Re-derived 2026-09-08.
         */
        NOT_YET_ENFORCED,
        /**
         * The define's <b>own statement</b> ({@code PLAN-engine-gap-define-has-no-data}, RV-P35
         * LOW-1): the Define provider answers it from its {@code DefineXMLProvider} and never from
         * its datatable-backed fallback (HND-D4), so the capability rule (forward to every
         * delegate) cannot hold for it; every OTHER decorator must forward it to its delegate, and
         * the Define provider must read its define and not name a delegate field. Both halves are
         * checked by {@link #everyDecoratorForwardsTheDefinesOwnStatements} over
         * {@link #DEFINE_OWN_STATEMENTS}, so a future decorator that forgets the forward reds
         * instead of answering "not stated".
         */
        DEFINE_OWN_STATEMENT
    }


    /** One interface {@code default} a decorator may inherit, with the reason it may. */
    private record InheritableDefault(String signature, Why why, String note)
    {
    }

    private static InheritableDefault inheritable(String aSignature, Why aWhy, String aNote)
    {
        return new InheritableDefault(aSignature, aWhy, aNote);
    }

    /**
     * The interface {@code default}s a decorator is <b>not</b> required to delegate.
     *
     * <p>
     * ⚠⚠ This list is not a blessing, it is a <b>ledger</b>. Every {@code default} on
     * {@link MetadataProvider} must appear either here or in {@link #CAPABILITY_METHODS}, and
     * {@link #everyInterfaceDefaultIsClassified()} derives that population from the interface's own
     * source. A {@code default} added to {@code MetadataProvider} tomorrow reds until a human puts
     * it in one list or the other. That test exists because the hand-maintained
     * {@code CAPABILITY_METHODS} had, since the day the guard was written, omitted the
     * <em>oldest</em> pair on the interface — {@code getDeclaredDatasetClass} /
     * {@code getDeclaredSubClasses} (Fix #119) — while its own javadoc warned that a guard which
     * does not grow with the interface passes while the newest method is undelegated.
     * </p>
     *
     * <p>
     * ⛔ A {@link Why#NOT_YET_ENFORCED} row is a <b>known, measured gap</b>, not a safety argument:
     * such a default returns a constant "unknown", exactly like a capability method. Every note
     * below was re-derived on 2026-09-08 against the decorators in this tree, from whether the
     * class declares a forwarding {@code @Override} — not carried over from the monorepo's
     * four-decorator measurement, which is how two rows came to be excused by a class that does not
     * exist here. Until 2026-10-16 the block held 13 Library-flavoured accessors that
     * {@code DefineXmlMetadataProvider} did not pass on to its optional {@code fallback};
     * {@code PLAN-bugfix-engine-define} DX (BD5 (a)) forwarded them and promoted the rows to
     * {@link #CAPABILITY_METHODS}, so the one row left is the deliberate
     * {@code getIgAbsentVariableMetadata} exemption.
     * </p>
     */
    private static final List<InheritableDefault> INHERITABLE_DEFAULTS = List.of(//
            inheritable("getDatasetClass(String, String)", Why.SELF_DELEGATING,
                    "the interface body is `return getDatasetClass(aCdiscDomain)`, so it lands in "
                            + "the one-arg form's override; note the one-arg form is itself only "
                            + "NOT_YET_ENFORCED below"),
            inheritable("getDatasetClass(String, String, Set<String>)", Why.SELF_DELEGATING,
                    "the interface body is `return getDatasetClass(aMemberName, aCdiscDomain)`, "
                            + "which chains to the one-arg form"),
            // PLAN-bugfix-engine-define DX (BD5 (a), owner 2026-10-15): the 13 Library-flavoured
            // accessors that sat here as NOT_YET_ENFORCED — DefineXmlMetadataProvider declaring no
            // override — are forwarded now and live in CAPABILITY_METHODS. P0 of that plan traced
            // every define-slot reader: none calls any of the 13 (they are read on the LIBRARY
            // provider only), so the forwards move no answer; they make this ledger exact.
            inheritable("getIgAbsentVariableMetadata(IDataTable, DatasetResolver, String, String)",
                    Why.NOT_YET_ENFORCED,
                    "not delegated by DefineXmlMetadataProvider, deliberately: it is only ever the "
                            + "DEFINE provider and this is the last tier of the LIBRARY variable "
                            + "read, so a forward to its fallback would be dead code "
                            + "(PLAN-library-var-custom-domains S4); CompanionDomainsProvider DOES "
                            + "delegate it"),
            // PLAN-corej-engine-followups-0e EF5 (a) (2026-10-24), classified by
            // PLAN-corej-engine-gaps-send phase 3 — the EF5 commit added the default without
            // running this guard, which then red on the unclassified signature.
            inheritable("getDefineDeclaredSubClasses(String)", Why.DEFINE_OWN_STATEMENT,
                    "not forwarded by DefineXmlMetadataProvider, deliberately: the accessor is the "
                            + "define's OWN def:SubClass statement behind ds_subclass(\"DEFINE\") "
                            + "(null when the define does not declare the dataset), and a forward "
                            + "to the library fallback would hand back the merged "
                            + "getDeclaredSubClasses answer the accessor promises not to give. "
                            + "CompanionDomainsProvider and the .cdt harness's "
                            + "ScenarioDeclaredScopeProvider DO delegate it, pinned behaviourally: "
                            + "CompanionDomainsProviderTest.defineDeclaredSubclassesAreTheBasesOwn"
                            + "StatementNotTheMergedList and ScenarioDeclaredScopeProviderTest."
                            + "defineDeclaredSubclassesAnswerForThePrimaryAndDelegateTheRest "
                            + "(J-a fold R4; DatasetSubclassAccessorTest reads its own stub, not "
                            + "the decorators)"),
            // PLAN-corej-engine-pack-l-gaps P4 (EG-FSC-01), classified the way its precedent
            // getDefineDeclaredSubClasses is
            inheritable("getDefineStandardReference(String)", Why.DEFINE_OWN_STATEMENT,
                    "not forwarded by DefineXmlMetadataProvider, deliberately: the accessor is the "
                            + "define's OWN def:IsNonStandard / def:StandardOID statement behind "
                            + "ds_is_nonstandard(\"DEFINE\"), which the datatable-backed fallback "
                            + "does not carry, so it answers from its DefineXMLProvider. "
                            + "CompanionDomainsProvider and the .cdt harness's "
                            + "ScenarioDeclaredScopeProvider DO delegate it, pinned behaviourally: "
                            + "DatasetNonStandardAccessorTest.theDefineProviderAnswersItsOwnDefine"
                            + "AndTheDecoratorsForwardIt and ScenarioDeclaredScopeProviderTest."
                            + "everyProviderMethodIsDelegatedWithItsArgumentsAndAnswer"),
            // PLAN-engine-gap-define-has-no-data (EG-2, HND-D4), classified the way its
            // precedents getDefineDeclaredSubClasses / getDefineStandardReference are
            inheritable("getNoDataDatasetNames()", Why.DEFINE_OWN_STATEMENT,
                    "not forwarded by DefineXmlMetadataProvider to its fallback, deliberately: the "
                            + "def:HasNoData mark is the define's OWN statement behind "
                            + "define_no_data_dataset_names(), which the datatable-backed fallback "
                            + "does not carry, so it answers from its DefineXMLProvider (HND-D4). "
                            + "CompanionDomainsProvider and the .cdt harness's "
                            + "ScenarioDeclaredScopeProvider DO delegate it, pinned behaviourally: "
                            + "MetadataProviderDecoratorForwardingTest.companionProvider_forwardsTo"
                            + "TheBaseNotTheCompanion, ScenarioDeclaredScopeProviderTest."
                            + "everyProviderMethodIsDelegatedWithItsArgumentsAndAnswer and "
                            + "DefineNoDataDatasetNamesTest.theDefineProviderForwardsTheOdmAndNever"
                            + "FallsBack"));

    /**
     * The declaration patterns of the {@link Why#DEFINE_OWN_STATEMENT} rows of
     * {@link #INHERITABLE_DEFAULTS} (RV-P35 LOW-1); the two lists are held equal by
     * {@link #everyDecoratorForwardsTheDefinesOwnStatements}.
     */
    private static final List<Capability> DEFINE_OWN_STATEMENTS = List.of(
            capability("getDefineDeclaredSubClasses(String)", LIST_OF_STRING),
            capability("getDefineStandardReference(String)",
                    "(?<![\\w.])(?:[\\w.]+\\.)?DefineStandardReference\\s+%s\\s*"
                            + "\\(\\s*String\\s+(\\w+)\\s*\\)"),
            capability("getNoDataDatasetNames()", LIST_OF_STRING_NULLARY));

    /** A class-body field typed {@code DefineXMLProvider} marks the Define provider itself. */
    private static final Pattern DEFINE_XML_PROVIDER_TYPE = Pattern
            .compile("\\bDefineXMLProvider\\b");

    /**
     * One capability method, as its human-readable signature plus the pattern that proves a
     * decorator <b>declared</b> it. Matching on the bare name is not enough once the interface
     * carries overloads: while the one-arg conveniences existed,
     * {@code contains("getRequiredVariablesForStructure(String ")} was satisfied by the one-arg
     * form <em>and</em> by the two-arg form, so a guard keyed on names alone would have passed
     * while the primary overload went undelegated — the guard failing at the one job it exists for,
     * in exactly the way Fix #369's rename was written to prevent.
     */
    private record Capability(String signature, String name, Pattern declaration)
    {
    }

    private static Capability capability(String aSignature, String aPatternTemplate)
    {
        String name = aSignature.substring(0, aSignature.indexOf('('));
        return new Capability(aSignature, name,
                Pattern.compile(String.format(aPatternTemplate, name)));
    }

    /**
     * A field declaration at class-body level: modifiers and annotations (in any order, any or none
     * — {@code package-private} included), a type, a name, an optional initialiser.
     *
     * <p>
     * ⚠ The old version of this pattern demanded {@code private|protected|public} and forbade an
     * {@code =}, which is why a package-private field, an initialised field, a
     * {@code MetadataLibraryProvider}-typed field or a {@code List<MetadataProvider>} field made
     * the whole class invisible. Whether a matched type actually names a provider is decided
     * separately ({@link #delegateFields}) against the set of provider type names discovered by the
     * scan, so {@code List<MetadataProvider>}, {@code MetadataProvider[]} and a concrete provider
     * type all count.
     * </p>
     */
    private static final Pattern FIELD = Pattern.compile("(?m)^[ \\t]+"
            + "(?:(?:@\\w+(?:\\([^()]*\\))?|private|protected|public|static|final|transient"
            + "|volatile)[ \\t\\n]+)*"
            + "([\\w.]+(?:[ \\t]*<[^;{}()]*>)?(?:[ \\t]*\\[[ \\t]*\\])*)[ \\t]+(\\w+)"
            + "[ \\t]*(?:=[^;{}]*)?;");

    /** One implementation of {@link MetadataProvider}, with its comment-free source. */
    private record Impl(Path path, String fileName, String stripped)
    {
    }

    // ---- the scan -----------------------------------------------------------------

    /**
     * Every implementation of {@link MetadataProvider} under {@link #SCAN_ROOTS}, with comments and
     * string literals already blanked.
     *
     * <p>
     * A provider declared inside a {@code *Test.java} is that one test's local double: it is
     * constructed and consumed in the same file, so an omission there cannot propagate. A provider
     * with its own file is a shared component — the engine's own, or one the .cdt harness and the
     * rulespec suites hand to the engine — and that is where a missing delegation silences other
     * people's tests.
     * </p>
     */
    private static List<Impl> providerSources() throws IOException
    {
        List<Impl> out = new ArrayList<>();
        for (String root : SCAN_ROOTS)
        {
            Path dir = REPO_ROOT.resolve(root);
            assertTrue(Files.isDirectory(dir), dir + " not found — the guard would pass vacuously");
            try (Stream<Path> files = Files.walk(dir))
            {
                for (Path p : files.filter(f -> f.toString().endsWith(".java"))
                        .filter(f -> !f.toString().contains("/target/"))
                        .filter(f -> !f.toString().contains("/node_modules/"))
                        .filter(f -> !f.getFileName().toString().endsWith("Test.java")).toList())
                {
                    String raw = Files.readString(p, StandardCharsets.UTF_8);
                    if (!raw.contains("implements MetadataProvider"))
                    {
                        continue;
                    }
                    // ⚠ A text block would defeat the literal blanker below and could corrupt the
                    // brace depths the field scan relies on. Refuse to analyse rather than analyse
                    // wrongly — silence is the failure mode this whole rewrite is about.
                    assertTrue(!raw.contains("\"\"\""),
                            p + " contains a text block; "
                                    + MetadataProviderDecoratorDelegationGuardTest.class
                                            .getSimpleName()
                                    + " cannot reliably blank one, so its brace analysis would be "
                                    + "unsound. Teach stripCommentsAndLiterals about text blocks "
                                    + "before landing this file.");
                    String stripped = stripCommentsAndLiterals(raw);
                    if (stripped.contains("implements MetadataProvider"))
                    {
                        out.add(new Impl(p, p.getFileName().toString(), stripped));
                    }
                }
            }
        }
        return out;
    }


    /**
     * Blanks comment bodies and string/char literal contents, preserving every offset and newline
     * so brace depths and match positions stay meaningful.
     *
     * <p>
     * ⚠ This is what kills the third evasion the review demonstrated: an override <b>commented
     * out</b>, whose signature text a {@code contains(..)} scan still happily found.
     * </p>
     */
    private static String stripCommentsAndLiterals(String aSource)
    {
        char[] out = aSource.toCharArray();
        int n = out.length;
        int i = 0;
        while (i < n)
        {
            char c = aSource.charAt(i);
            if (c == '/' && i + 1 < n && aSource.charAt(i + 1) == '/')
            {
                int end = aSource.indexOf('\n', i);
                end = end < 0 ? n : end;
                blank(out, i, end, false);
                i = end;
            }
            else if (c == '/' && i + 1 < n && aSource.charAt(i + 1) == '*')
            {
                int end = aSource.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                blank(out, i, end, true);
                i = end;
            }
            else if (c == '"' || c == '\'')
            {
                int end = literalEnd(aSource, i, c);
                blank(out, i + 1, end - 1, false);
                i = end;
            }
            else
            {
                i++;
            }
        }
        return new String(out);
    }


    private static void blank(char[] aOut, int aFrom, int aTo, boolean aKeepNewlines)
    {
        for (int k = Math.max(aFrom, 0); k < Math.min(aTo, aOut.length); k++)
        {
            if (!aKeepNewlines || aOut[k] != '\n')
            {
                aOut[k] = ' ';
            }
        }
    }


    /** Index one past the closing quote of the literal opening at {@code aStart}. */
    private static int literalEnd(String aSource, int aStart, char aQuote)
    {
        int j = aStart + 1;
        while (j < aSource.length() && aSource.charAt(j) != aQuote)
        {
            if (aSource.charAt(j) == '\\')
            {
                j++;
            }
            j++;
        }
        return Math.min(j + 1, aSource.length());
    }


    /**
     * Brace depth at every offset. An opening brace carries the depth <em>outside</em> it and a
     * closing brace the depth outside too, so a member of a top-level class body sits at depth 1
     * and a local inside one of its methods at depth 2 or more.
     */
    private static int[] braceDepths(String aStripped)
    {
        int[] depth = new int[aStripped.length()];
        int d = 0;
        for (int i = 0; i < aStripped.length(); i++)
        {
            char c = aStripped.charAt(i);
            if (c == '{')
            {
                depth[i] = d;
                d++;
            }
            else if (c == '}')
            {
                d--;
                depth[i] = d;
            }
            else
            {
                depth[i] = d;
            }
        }
        return depth;
    }


    /**
     * The names of the class's delegate fields — the class-body fields whose type names a provider.
     *
     * <p>
     * Restricting to depth 1 keeps method locals out. The consequence of a delegate field the scan
     * cannot see is <b>not</b> a silent skip: {@link #PINNED} turns it into a red naming the class.
     * </p>
     */
    private static List<String> delegateFields(Impl aImpl, Pattern aProviderTypeName)
    {
        int[] depth = braceDepths(aImpl.stripped());
        List<String> fields = new ArrayList<>();
        Matcher m = FIELD.matcher(aImpl.stripped());
        while (m.find())
        {
            if (depth[m.start()] == 1 && aProviderTypeName.matcher(m.group(1)).find())
            {
                fields.add(m.group(2));
            }
        }
        return fields;
    }


    /** A word-boundary alternation over {@code MetadataProvider} and every discovered impl name. */
    private static Pattern providerTypeNames(List<Impl> aImpls)
    {
        List<String> names = new ArrayList<>();
        names.add("MetadataProvider");
        for (Impl impl : aImpls)
        {
            names.add(impl.fileName().substring(0, impl.fileName().length() - ".java".length()));
        }
        // Longest first so an alternation never settles for a proper prefix.
        names.sort((a, b) -> Integer.compare(b.length(), a.length()));
        return Pattern.compile("\\b(?:" + String.join("|", names) + ")\\b");
    }


    /** The body of the member whose declaration ends at {@code aFrom}, by brace matching. */
    private static @Nullable String bodyAfter(String aStripped, int aFrom)
    {
        int open = aStripped.indexOf('{', aFrom);
        if (open < 0)
        {
            return null;
        }
        int d = 0;
        for (int j = open; j < aStripped.length(); j++)
        {
            char c = aStripped.charAt(j);
            if (c == '{')
            {
                d++;
            }
            else if (c == '}')
            {
                d--;
                if (d == 0)
                {
                    return aStripped.substring(open + 1, j);
                }
            }
        }
        return null;
    }

    // ---- the checks ---------------------------------------------------------------


    /**
     * Whether {@code aBody} really forwards: it names at least one delegate field, and it either
     * invokes {@code aName} on some receiver passing exactly {@code aParams} in order, or hands the
     * method on as an unbound method reference (which forwards everything by construction).
     */
    private static boolean forwards(String aBody, String aName, List<String> aParams,
            List<String> aFields)
    {
        boolean namesDelegate = aFields.stream().anyMatch(
                f -> Pattern.compile("\\b" + Pattern.quote(f) + "\\b").matcher(aBody).find());
        if (!namesDelegate)
        {
            return false;
        }
        if (Pattern.compile("::\\s*" + Pattern.quote(aName) + "\\b").matcher(aBody).find())
        {
            return true;
        }
        StringBuilder args = new StringBuilder();
        for (String p : aParams)
        {
            if (args.length() > 0)
            {
                args.append("\\s*,\\s*");
            }
            args.append("\\b").append(Pattern.quote(p)).append("\\b");
        }
        String call = "(?<![\\w.])\\w+\\s*\\.\\s*" + Pattern.quote(aName) + "\\s*\\(\\s*" + args
                + "\\s*\\)";
        return Pattern.compile(call).matcher(aBody).find();
    }


    @Test
    void everyDecoratorDelegatesEveryCapabilityMethod() throws IOException
    {
        List<Impl> impls = providerSources();
        assertTrue(impls.size() >= MIN_IMPLEMENTATIONS,
                "expected at least " + MIN_IMPLEMENTATIONS + " MetadataProvider implementations, "
                        + "found " + impls.size() + " "
                        + impls.stream().map(Impl::fileName).toList()
                        + ". The scan has stopped seeing the population it exists to check — fix "
                        + "the scan, do not lower the floor.");
        Pattern providerTypeName = providerTypeNames(impls);

        List<String> offenders = new ArrayList<>();
        int decorators = 0;
        int checks = 0;
        for (Impl impl : impls)
        {
            List<String> fields = delegateFields(impl, providerTypeName);
            if (fields.isEmpty())
            {
                continue;
            }
            decorators++;
            String src = impl.stripped();
            for (Capability method : CAPABILITY_METHODS)
            {
                checks++;
                Matcher m = method.declaration().matcher(src);
                if (!m.find())
                {
                    offenders.add(impl.fileName() + " does not declare " + method.signature());
                    continue;
                }
                // @Override, in the run of tokens since the previous member ended. Comments are
                // already blanked, so nothing here can be prose.
                int prev = Math.max(
                        Math.max(src.lastIndexOf(';', m.start()), src.lastIndexOf('}', m.start())),
                        src.lastIndexOf('{', m.start()));
                if (!src.substring(prev + 1, m.start()).contains("@Override"))
                {
                    offenders.add(impl.fileName() + " declares " + method.signature()
                            + " without @Override — it is not overriding the interface default");
                    continue;
                }
                String body = bodyAfter(src, m.end());
                if (body == null)
                {
                    offenders.add(impl.fileName() + " declares " + method.signature()
                            + " with no body the guard can read");
                    continue;
                }
                List<String> params = new ArrayList<>();
                for (int g = 1; g <= m.groupCount(); g++)
                {
                    if (m.group(g) != null)
                    {
                        params.add(m.group(g));
                    }
                }
                if (!forwards(body, method.name(), params, fields))
                {
                    offenders.add(impl.fileName() + " declares " + method.signature()
                            + " but its body does not forward to one of " + fields + " passing "
                            + (params.isEmpty() ? "the call" : params + " through in order"));
                }
            }
        }

        assertEquals(List.of(), offenders,
                "a MetadataProvider decorator inherits a capability default, or overrides it "
                        + "without really delegating, and so answers on behalf of a provider it "
                        + "cannot speak for. Depending on the method, ADaM required_variables() "
                        + "silently falls back to domain keying (Fix #368), a degraded CDISC "
                        + "Library silently stops skipping (Fix #369), or the SKIP diagnostic "
                        + "reports 'declared product(s) <unknown>' — with no exception, no SKIP "
                        + "and no log line anywhere");
        assertEquals(MIN_DECORATORS, decorators,
                "the guard analysed " + decorators + " decorators; " + MIN_DECORATORS
                        + " are pinned in PINNED. A decorator that stops being recognised runs "
                        + "zero checks and would otherwise report green — see PINNED's javadoc.");
        assertEquals(MIN_DECORATORS * CAPABILITY_METHODS.size(), checks,
                "the guard executed " + checks + " delegation checks; it must execute one per "
                        + "(decorator × capability method)");
    }


    @Test
    void theRoleOfEveryImplementationIsPinnedSoANewOneForcesADecision() throws IOException
    {
        List<Impl> impls = providerSources();
        Pattern providerTypeName = providerTypeNames(impls);
        Map<String, Role> found = new LinkedHashMap<>();
        for (Impl impl : impls)
        {
            found.put(impl.fileName(),
                    delegateFields(impl, providerTypeName).isEmpty() ? Role.LEAF : Role.DECORATOR);
        }
        // If this fails, either a new MetadataProvider implementation appeared (decide whether it
        // is a decorator — delegate every capability method — or a leaf, then add it here), or an
        // existing one changed role. ⚠ A pinned DECORATOR that now reads LEAF almost never means
        // the class stopped wrapping: it means the scan can no longer see its delegate field, and
        // that class is now checked by nothing. Make the field visible or extend delegateFields();
        // do NOT edit the pin to match.
        assertEquals(new TreeMap<>(PINNED), new TreeMap<>(found),
                "the set or the role of the MetadataProvider implementations changed. A pinned "
                        + "DECORATOR reading LEAF means the guard lost sight of its delegate "
                        + "field, so every delegation check for that class silently stopped "
                        + "running — declare the field directly in the class body with a type "
                        + "naming a provider, or extend delegateFields(); do not edit PINNED to "
                        + "agree with the scan.");
    }

    // ---- deriving the population from the interface itself -------------------------

    /**
     * A {@code default} method declared directly on the interface: exactly four spaces of indent,
     * the {@code default} keyword, a return type carrying no parenthesis, then the name.
     */
    private static final Pattern INTERFACE_DEFAULT = Pattern
            .compile("(?m)^ {4}default\\s+[^;{}():]*?(\\w+)\\s*\\(");

    /** {@code MetadataProvider.java} — the source the required set has to be derived from. */
    private static Path metadataProviderSource()
    {
        Path p = REPO_ROOT.resolve("lib").resolve("cumba-oss-corej-core").resolve("src")
                .resolve("main").resolve("java").resolve("net").resolve("cumba").resolve("corej")
                .resolve("core").resolve("exec").resolve("MetadataProvider.java");
        assertTrue(Files.isRegularFile(p),
                p + " not found — the derivation would pass vacuously. If the interface moved, "
                        + "point this method at its new home.");
        return p;
    }


    /** Index of the parenthesis closing the one at {@code aOpen}. */
    private static int matchingParen(String aSource, int aOpen)
    {
        int d = 0;
        for (int j = aOpen; j < aSource.length(); j++)
        {
            char c = aSource.charAt(j);
            if (c == '(')
            {
                d++;
            }
            else if (c == ')')
            {
                d--;
                if (d == 0)
                {
                    return j;
                }
            }
        }
        throw new IllegalStateException("unbalanced parameter list at " + aOpen);
    }


    /**
     * The parameter <em>types</em> of a declaration's parameter list, annotations and parameter
     * names removed, so {@code @Nullable Set<String> aActualColumns} reads {@code Set<String>} and
     * two overloads are told apart by their types alone.
     */
    private static String parameterTypes(String aParameterList)
    {
        List<String> types = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < aParameterList.length(); i++)
        {
            char c = aParameterList.charAt(i);
            if (c == '<' || c == '(' || c == '[')
            {
                depth++;
            }
            else if (c == '>' || c == ')' || c == ']')
            {
                depth--;
            }
            if (c == ',' && depth == 0)
            {
                types.add(current.toString());
                current.setLength(0);
            }
            else
            {
                current.append(c);
            }
        }
        if (!current.toString().isBlank())
        {
            types.add(current.toString());
        }
        List<String> out = new ArrayList<>();
        for (String type : types)
        {
            String cleaned = type.replaceAll("@\\w+\\s*", "").trim().replaceAll("\\s+", " ");
            out.add(cleaned.substring(0, cleaned.lastIndexOf(' ')).trim());
        }
        return String.join(", ", out);
    }


    /** Every {@code default} declared on {@link MetadataProvider}, as {@code name(Type, Type)}. */
    private static List<String> declaredDefaultSignatures() throws IOException
    {
        String src = stripCommentsAndLiterals(
                Files.readString(metadataProviderSource(), StandardCharsets.UTF_8));
        List<String> out = new ArrayList<>();
        Matcher m = INTERFACE_DEFAULT.matcher(src);
        while (m.find())
        {
            int open = src.indexOf('(', m.end() - 1);
            int close = matchingParen(src, open);
            out.add(m.group(1) + "(" + parameterTypes(src.substring(open + 1, close)) + ")");
        }
        return out;
    }


    /**
     * RV-P35 LOW-1: the {@link Why#DEFINE_OWN_STATEMENT} rows. The Define provider (the decorator
     * holding a {@code DefineXMLProvider} field) must override each one, read its define and name
     * no delegate field — the fallback carries no such statement (HND-D4); every other decorator
     * must override each one and forward it to a delegate with its arguments. Before, the three
     * rows were NOT_YET_ENFORCED and only behavioural tests per decorator noticed a missing
     * forward.
     */
    @Test
    void everyDecoratorForwardsTheDefinesOwnStatements() throws IOException
    {
        Set<String> rows = new TreeSet<>();
        for (InheritableDefault d : INHERITABLE_DEFAULTS)
        {
            if (d.why() == Why.DEFINE_OWN_STATEMENT)
            {
                rows.add(d.signature());
            }
        }
        Set<String> patterned = new TreeSet<>();
        for (Capability c : DEFINE_OWN_STATEMENTS)
        {
            patterned.add(c.signature());
        }
        assertEquals(rows, patterned,
                "every DEFINE_OWN_STATEMENT row needs a declaration pattern in "
                        + "DEFINE_OWN_STATEMENTS, and only those rows");

        List<Impl> impls = providerSources();
        Pattern providerTypeName = providerTypeNames(impls);
        List<String> offenders = new ArrayList<>();
        List<String> defineProviders = new ArrayList<>();
        int decorators = 0;
        int checks = 0;
        for (Impl impl : impls)
        {
            List<String> fields = delegateFields(impl, providerTypeName);
            if (fields.isEmpty())
            {
                continue;
            }
            decorators++;
            String src = impl.stripped();
            List<String> defineFields = new ArrayList<>();
            int[] depth = braceDepths(src);
            Matcher f = FIELD.matcher(src);
            while (f.find())
            {
                if (depth[f.start()] == 1 && DEFINE_XML_PROVIDER_TYPE.matcher(f.group(1)).find())
                {
                    defineFields.add(f.group(2));
                }
            }
            if (!defineFields.isEmpty())
            {
                defineProviders.add(impl.fileName());
            }
            for (Capability method : DEFINE_OWN_STATEMENTS)
            {
                checks++;
                Matcher m = method.declaration().matcher(src);
                if (!m.find())
                {
                    offenders.add(impl.fileName() + " does not declare " + method.signature());
                    continue;
                }
                int prev = Math.max(
                        Math.max(src.lastIndexOf(';', m.start()), src.lastIndexOf('}', m.start())),
                        src.lastIndexOf('{', m.start()));
                String body = bodyAfter(src, m.end());
                if (!src.substring(prev + 1, m.start()).contains("@Override") || body == null)
                {
                    offenders.add(impl.fileName() + " declares " + method.signature()
                            + " without @Override or without a readable body");
                    continue;
                }
                if (!defineFields.isEmpty())
                {
                    boolean readsDefine = defineFields.stream()
                            .anyMatch(d -> Pattern
                                    .compile("(?<![\\w.])" + Pattern.quote(d) + "\\s*\\.")
                                    .matcher(body).find());
                    boolean namesDelegate = fields.stream()
                            .anyMatch(d -> Pattern.compile("(?<![\\w.])" + Pattern.quote(d) + "\\b")
                                    .matcher(body).find());
                    if (!readsDefine || namesDelegate)
                    {
                        offenders.add(impl.fileName() + " " + method.signature()
                                + " must answer from " + defineFields + " and name none of "
                                + fields + " (the define's own statement, HND-D4)");
                    }
                    continue;
                }
                List<String> params = new ArrayList<>();
                for (int g = 1; g <= m.groupCount(); g++)
                {
                    if (m.group(g) != null)
                    {
                        params.add(m.group(g));
                    }
                }
                if (!forwards(body, method.name(), params, fields))
                {
                    offenders.add(impl.fileName() + " declares " + method.signature()
                            + " but its body does not forward to one of " + fields);
                }
            }
        }
        assertEquals(List.of(), offenders,
                "a decorator inherits or mis-forwards the define's own statement: it would answer "
                        + "'not stated' (null / NOT_SERVED / no marked dataset) on behalf of a "
                        + "define that states it");
        assertEquals(List.of("DefineXmlMetadataProvider.java"), defineProviders,
                "exactly one decorator is the Define provider (a DefineXMLProvider field); if the "
                        + "scan sees none, the define half above checked nothing");
        assertEquals(MIN_DECORATORS, decorators, "the decorators PINNED names");
        assertEquals(MIN_DECORATORS * DEFINE_OWN_STATEMENTS.size(), checks,
                "one check per (decorator x own-statement method)");
    }


    /**
     * ⭐ Phase 11 finding F4b — the required set is <b>derived from the interface</b>, not
     * hand-maintained.
     *
     * <p>
     * {@link #CAPABILITY_METHODS} carried a javadoc warning to "add to this list whenever such a
     * method is added to the interface", and that warning did not work: the <em>oldest</em> pair on
     * the interface, {@code getDeclaredDatasetClass} / {@code getDeclaredSubClasses} (Fix #119),
     * had never been added, and {@code CompanionDomainsProvider} inherited both defaults on every
     * companion-wrapped ADaM run. A list that a human has to remember to grow is the same defect
     * class as a decorator that a human has to remember to update — which is the thing this whole
     * file exists to catch. So the population comes from {@code MetadataProvider.java} itself, and
     * every {@code default} on it must be classified: required to be delegated
     * ({@link #CAPABILITY_METHODS}) or explicitly, individually excused
     * ({@link #INHERITABLE_DEFAULTS}). A new {@code default} belongs to neither until someone says
     * so, and until then this reds.
     * </p>
     */
    @Test
    void everyInterfaceDefaultIsClassified() throws IOException
    {
        List<String> declared = declaredDefaultSignatures();
        assertTrue(declared.size() >= MIN_INTERFACE_DEFAULTS,
                "parsed only " + declared.size() + " default methods from "
                        + metadataProviderSource() + ", expected at least " + MIN_INTERFACE_DEFAULTS
                        + " — the parse has broken, and a broken parse "
                        + "classifies nothing while looking green. Fix INTERFACE_DEFAULT, do not "
                        + "lower the floor.");
        assertEquals(declared.size(), new TreeSet<>(declared).size(),
                "two interface defaults reduced to the same signature key, so one of them cannot "
                        + "be classified independently: " + declared);

        assertEquals(MIN_CAPABILITIES, CAPABILITY_METHODS.size(),
                "CAPABILITY_METHODS changed size; every entry is a delegation a decorator must "
                        + "make, so removing one silently stops enforcing it");

        Set<String> required = new TreeSet<>();
        for (Capability c : CAPABILITY_METHODS)
        {
            required.add(c.signature());
        }
        Set<String> excused = new TreeSet<>();
        for (InheritableDefault d : INHERITABLE_DEFAULTS)
        {
            excused.add(d.signature());
        }
        Set<String> both = new TreeSet<>(required);
        both.retainAll(excused);
        assertEquals(Set.of(), both,
                "a default cannot be both required and excused — decide which it is");

        Set<String> classified = new TreeSet<>(required);
        classified.addAll(excused);
        assertEquals(new TreeSet<>(declared), classified,
                "MetadataProvider's default methods and the guard's classification of them have "
                        + "diverged. A default present on the interface but absent here is "
                        + "UNCLASSIFIED: no decorator is required to delegate it and nobody has "
                        + "said that is safe — add it to CAPABILITY_METHODS (with a declaration "
                        + "pattern) or to INHERITABLE_DEFAULTS (with a reason). A signature listed "
                        + "here but absent from the interface is stale; delete it.");
    }
}
