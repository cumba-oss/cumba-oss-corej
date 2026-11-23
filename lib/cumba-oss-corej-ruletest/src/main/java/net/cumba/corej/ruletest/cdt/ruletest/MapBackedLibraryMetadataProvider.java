package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import net.cumba.corej.core.exec.AdamSourceDomain;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.LibraryLists;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.QualifierLabel;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.corej.core.metadata.CodelistUnionExtensibility;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.define.conformance.ct.CodelistClass;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import org.jspecify.annotations.Nullable;

/**
 * Test-only {@link MetadataProvider} backed by in-memory maps. Supports every Library read the
 * registry functions make ({@code LibraryLists}, {@code ScalarMetadataFunctions}, the codelist
 * functions — dataset-filtered variables, model-filtered variables, valid codelist dates). Every
 * lookup returns a safe empty default when the builder hasn't been told about the domain or
 * codelist, so tests only declare the fragments of the Library their rule actually reads.
 *
 * <p>
 * Domain / codelist keys are normalised to upper case, matching the engine's own case-folding.
 * </p>
 *
 * <p>
 * Typical use inside a test:
 * </p>
 *
 * <pre>{@code
 *
 * MetadataProvider lib = MapBackedLibraryMetadataProvider.builder().standard("adamig")
 *         .version("1-3").datasetClass("ADLBC", "BDS")
 *         .requiredVariables("DM", "STUDYID", "USUBJID", "SUBJID")
 *         .codelistTerms("C66731", "Y", "N").build();
 * }</pre>
 */
public final class MapBackedLibraryMetadataProvider implements MetadataProvider
{

    /** The ADSL rows serve the D9 tier of every other dataset's variable read. */
    private static final String ADSL = "ADSL";

    private final String standard;

    private final String version;

    private final Map<String, List<String>> requiredVariables;

    private final Map<String, List<String>> expectedVariables;

    /**
     * Fix #368: Required variables keyed by ADaM <b>data structure</b>, not by domain.
     *
     * <p>
     * ⚠ Its presence is what makes {@link #supportsStructureKeyedVariables()} true, and that is
     * deliberate: a scenario that declares only the domain-keyed {@code required-variables} keeps
     * exercising the SDTM path, so an ADaM scenario written the old way cannot silently look like
     * it covers the structure-keyed one. The three {@code PMDA-AD0047} fixtures did exactly that
     * before Fix #368 — they hand-substituted {@code TRT01P} for the published {@code TRTxxP} and
     * keyed by {@code ADSL}, the one name where domain and structure coincide, so they passed while
     * the shipped rule was both vacuous and false-firing.
     * </p>
     */
    private final Map<String, List<String>> requiredVariablesForStructure;

    private final Map<String, List<String>> columnOrder;

    private final Map<String, List<String>> modelColumnOrder;

    private final Set<String> customDomains;

    private final Map<String, List<String>> codelistTerms;

    private final Map<String, Map<String, Map<String, String>>> variableMetadata;

    /**
     * CT2003 — per (domain, variable) submission value → NCI concept id ("C-code") maps, the input
     * of {@link MetadataProvider#getCodelistCodeMap}. Same three-level shape as
     * {@link #variableMetadata}: domain and variable keys are upper-cased, the innermost keys (the
     * codelist terms' submission values, e.g. {@code "Albumin"}) are stored <b>verbatim</b> because
     * the accessor looks them up with the cell value exactly as submitted.
     */
    private final Map<String, Map<String, Map<String, String>>> codelistCodes;

    private final Map<String, List<Map<String, String>>> domainVariables;

    private final Map<String, List<Map<String, String>>> modelVariables;

    /**
     * EC-85 — per observation <b>class</b> model-variable lists ({@code #library
     * model-class-variables CLASS NAME:ROLE ...}), the input of
     * {@link MetadataProvider#getModelVariablesForClass}. Class-keyed where {@link #modelVariables}
     * is domain-keyed; names are served unsubstituted ({@code --TERM}) exactly like
     * {@code model-variables}, and the executor's fallback path substitutes the dataset's prefix.
     */
    private final Map<String, List<Map<String, String>>> modelClassVariables;

    private final Map<String, Map<String, String>> datasetMetadata;

    private final Map<String, Boolean> codelistExtensible;

    private final Map<String, Map<String, String>> codelistTermMappings;

    /**
     * Per-codelist term submission value → NCI concept id ("C-code") maps ({@code #library
     * codelist-term-ccodes CODELIST SUBMITTED=Cxxxxx ...}), the term-conceptId channel of
     * {@code MetadataProvider.getCodelist}. Same shape as {@link #codelistTermMappings}: the
     * codelist key is upper-cased, the term keys (submission values) are stored verbatim.
     *
     * <p>
     * ⚠ Distinct from {@link #codelistCodes}, which is <em>domain+variable</em> scoped and feeds
     * only {@link MetadataProvider#getCodelistCodeMap} (FDA/PMDA-CT2003) — the two are not
     * interchangeable.
     * </p>
     */
    private final Map<String, Map<String, String>> codelistTermCcodes;

    /**
     * Per-codelist term submission value → CDISC synonyms ({@code #library codelist-term-synonyms
     * CODELIST TERM SYN [SYN ...]}, one line per term), served as each term's
     * {@link MetadataKeys#TERM_SYNONYMS} meta value through {@link #getCodelist} — the channel
     * {@code codelist_terms(level="term", returntype="synonym")} reads, exactly as
     * {@code CdiscLibraryMetadataLibrary} projects a stored term's {@code synonyms}. The codelist
     * key is upper-cased, the term keys (submission values) and the synonyms are kept verbatim and
     * in declared order. A term the scenario gives no line carries no meta value (unpublished), so
     * a codelist without any line projects nothing and the rule SKIPs.
     */
    private final Map<String, Map<String, List<String>>> codelistTermSynonyms;

    /**
     * Per-codelist own attributes ({@code #library codelist-meta CODELIST ccode=C66734
     * pref="..."}): key {@code ccode} is the codelist NCI concept id, key {@code pref} its NCI
     * preferred term. The codelist's own submission value is the directive key itself.
     */
    private final Map<String, Map<String, String>> codelistMeta;

    /**
     * The model qualifier labels a scenario declares ({@code #library model-qualifier-label
     * NAME "LABEL"}, {@code PLAN-corej-engine-sdtm-increment-gaps} G-400): the input of
     * {@link MetadataProvider#getModelQualifierLabel}. None declared ⇒ the model is not served
     * ({@code Unservable}, the rule SKIPs); some declared ⇒ an undeclared name is not a qualifier.
     * Names are kept verbatim (case-sensitive, as the model's names are).
     */
    private final Map<String, String> modelQualifierLabels;

    /**
     * {@link #modelQualifierLabels} inverted, built once
     * ({@code PLAN-engine-model-qualifier-fragment} FQ-D8): label &rarr; every name declared with
     * it, the input of {@link MetadataProvider#getModelQualifierName}. A label of one name answers
     * it; of two or more, none.
     */
    private final Map<String, Set<String>> modelQualifierNames;

    /**
     * Per-CT-package attribute values ({@code #library codelist-attributes PKG "ATTRIBUTE" V ...}):
     * package id &rarr; attribute name &rarr; values, served by
     * {@link #getCodelistAttribute(String, String)} — what the {@code get_codelist_attributes}
     * function unions over the packages a row names ({@code CDISC-CG0288};
     * {@code PLAN-binding-expressions}). A package or attribute the scenario does not declare
     * answers the empty list, which the function turns into its unusable-answer signal (the rule
     * SKIPs). Package ids and attribute names are kept verbatim ({@code sdtmct-2024-09-27},
     * {@code "Term CCODE"}).
     */
    private final Map<String, Map<String, List<String>>> codelistAttributes;

    private final List<String> publishedCtPackages;

    /**
     * Fix #147 — the library's canonical dataset (domain) names, or {@code null} when the scenario
     * declares none. {@code null} rather than empty is load-bearing: the {@code known_domain_only}
     * expansion filter treats "the library serves no list" as undecidable and skips with a reason,
     * where an empty list would mean "no domain is known" and silently filter everything out.
     */
    private final @Nullable List<String> standardDatasetNames;

    /**
     * W4 ({@code PLAN-list-functions} D-W4-15) — the {@code #library standard-variable-names}
     * channel behind {@link #getStandardVariableNames()}, the source of the
     * {@code variable_names()} function (EC-13). {@code null} when the scenario declares none: the
     * function then answers "no standard variable names" and the rule SKIPs, exactly as a
     * production Library with no product loaded does.
     */
    private final @Nullable List<String> standardVariableNames;

    private MapBackedLibraryMetadataProvider(Builder b)
    {
        this.standard = b.standard;
        this.version = b.version;
        this.requiredVariables = Map.copyOf(b.requiredVariables);
        this.expectedVariables = Map.copyOf(b.expectedVariables);
        this.requiredVariablesForStructure = Map.copyOf(b.requiredVariablesForStructure);
        this.columnOrder = Map.copyOf(b.columnOrder);
        this.modelColumnOrder = Map.copyOf(b.modelColumnOrder);
        this.customDomains = Set.copyOf(b.customDomains);
        this.codelistTerms = Map.copyOf(b.codelistTerms);
        this.variableMetadata = deepCopy(b.variableMetadata);
        this.codelistCodes = deepCopy(b.codelistCodes);
        this.domainVariables = deepCopyList(b.domainVariables);
        this.modelVariables = deepCopyList(b.modelVariables);
        this.modelClassVariables = deepCopyList(b.modelClassVariables);
        this.datasetMetadata = deepCopyLeaf(b.datasetMetadata);
        this.codelistExtensible = Map.copyOf(b.codelistExtensible);
        this.codelistTermMappings = deepCopyLeaf(b.codelistTermMappings);
        this.codelistTermCcodes = deepCopyLeaf(b.codelistTermCcodes);
        Map<String, Map<String, List<String>>> synonyms = new HashMap<>();
        b.codelistTermSynonyms.forEach((codelist, byTerm) ->
        {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            byTerm.forEach((term, values) -> copy.put(term, List.copyOf(values)));
            synonyms.put(codelist, Collections.unmodifiableMap(copy));
        });
        this.codelistTermSynonyms = Collections.unmodifiableMap(synonyms);
        this.modelQualifierLabels = Map.copyOf(b.modelQualifierLabels);
        Map<String, Set<String>> names = new HashMap<>();
        b.modelQualifierLabels.forEach(
                (name, label) -> names.computeIfAbsent(label, _ -> new HashSet<>()).add(name));
        names.replaceAll((label, set) -> Set.copyOf(set));
        this.modelQualifierNames = Map.copyOf(names);
        this.codelistMeta = deepCopyLeaf(b.codelistMeta);
        Map<String, Map<String, List<String>>> attributes = new LinkedHashMap<>();
        b.codelistAttributes.forEach((pkg, byAttribute) ->
        {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            byAttribute.forEach((attribute, values) -> copy.put(attribute, List.copyOf(values)));
            attributes.put(pkg, Collections.unmodifiableMap(copy));
        });
        this.codelistAttributes = Collections.unmodifiableMap(attributes);
        this.publishedCtPackages = List.copyOf(b.publishedCtPackages);
        this.standardDatasetNames = b.standardDatasetNames == null ? null
                : List.copyOf(b.standardDatasetNames);
        this.standardVariableNames = b.standardVariableNames == null ? null
                : List.copyOf(b.standardVariableNames);
    }


    /** A new, empty builder: standard {@code test}, version {@code 1}, no declarations. */
    public static Builder builder()
    {
        return new Builder();
    }


    /** Empty provider — returns defaults for every call. */
    public static MapBackedLibraryMetadataProvider empty()
    {
        return builder().build();
    }


    /**
     * Construct a variable-metadata map with a subset of the keys
     * {@link MetadataProvider#getDomainVariables(String)} documents ({@code name}, {@code role},
     * {@code label}, {@code simpleDatatype}, {@code core}, {@code ordinal}, {@code codelist}). The
     * returned map preserves insertion order.
     */
    public static Map<String, String> var(String name, String role)
    {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("role", role);
        return m;
    }


    /**
     * Convenience for richer variable metadata. {@code extras} are interpreted as alternating
     * {@code key, value} pairs appended after {@code name} / {@code role}.
     */
    public static Map<String, String> var(String name, String role, String... extras)
    {
        if ((extras.length & 1) != 0)
        {
            throw new IllegalArgumentException("extras must be key/value pairs");
        }
        Map<String, String> m = var(name, role);
        for (int i = 0; i < extras.length; i += 2)
        {
            m.put(extras[i], extras[i + 1]);
        }
        return m;
    }

    // ---- MetadataProvider implementation --------------------------------


    @Override
    public List<String> getRequiredVariables(String aDomain)
    {
        return requiredVariables.getOrDefault(up(aDomain), List.of());
    }


    @Override
    public List<String> getExpectedVariables(String aDomain)
    {
        return expectedVariables.getOrDefault(up(aDomain), List.of());
    }


    @Override
    public boolean supportsStructureKeyedVariables()
    {
        return !requiredVariablesForStructure.isEmpty();
    }


    /**
     * The two-arg primary (see
     * {@link MetadataProvider#getRequiredVariablesForStructure(String, List)}).
     * {@code aSubclassTokens} is accepted and ignored: a scenario's
     * {@code required-variables-for-structure} map is authored per structure token, so there is no
     * published {@code subClass} axis here for a chain to walk. A scenario that wants to pin
     * subclass governance declares the two structures' outcomes as two tokens.
     */
    @Override
    public @Nullable List<String> getRequiredVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        // null, not List.of(): an undeclared structure means "the product has no such structure",
        // which must SKIP the rule. Declaring one with no variables is the empty-list case.
        return requiredVariablesForStructure.get(up(aStructureToken));
    }


    @Override
    public @Nullable List<String> getExpectedVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        // ADaM has no Exp core value, so Expected == Required. See MetadataProvider.
        return requiredVariablesForStructure.get(up(aStructureToken));
    }


    @Override
    public List<String> getColumnOrder(String aDomain)
    {
        return columnOrder.getOrDefault(up(aDomain), List.of());
    }


    /**
     * Serves the engine's class-aware {@code GET_MODEL_COLUMN_ORDER} resolution
     * ({@code getStandardModelVariables}) from the synthetic {@code #library model-column-order}
     * map. Returns {@code null} when the scenario declared no model order for the table's domain,
     * preserving the production library-not-available SKIP.
     */
    @Override
    public @Nullable List<String> getStandardModelVariables(IDataTable aTable,
            DatasetResolver aResolver)
    {
        String name = aTable.getMetaData().getName();
        List<String> order = name != null ? modelColumnOrder.get(up(name)) : null;
        return order == null || order.isEmpty() ? null : order;
    }


    @Override
    public boolean isDomainCustom(String aDomain)
    {
        return customDomains.contains(up(aDomain));
    }


    @Override
    public List<String> getCodelistTerms(String aCodelistCode)
    {
        return codelistTerms.getOrDefault(up(aCodelistCode), List.of());
    }


    /**
     * {@code PLAN-engine-gap-occds-domain-templates} OT-D9 — the structure-keyed read the engine's
     * tier 0 asks with the dataset in hand: the same template leg as
     * {@link #getVariableMetadata(String, String)}, with the dataset's source domains
     * ({@link AdamSourceDomain#domainClassesOf}, the product's own derivation) opening the store's
     * domain-template tier, so a scenario's {@code #library} row {@code --SEV} resolves an
     * {@code AESEV} exactly as the product's store row does. A non-ADaM scenario reads its rows
     * verbatim, as the two-argument form does (T2 review L3).
     */
    @Override
    public Map<String, String> getVariableMetadata(@Nullable IDataTable aTable,
            List<String> aStructures, List<String> aSubclasses, String aDomain, String aVariable)
    {
        if (!isAdamStandard())
        {
            return getVariableMetadata(aDomain, aVariable);
        }
        return LibraryTemplates.resolve(aVariable, candidatesFor(aDomain),
                AdamSourceDomain.domainClassesOf(aTable), AdamSourceDomain.TOPIC_TEMPLATE_APPLIES);
    }


    /**
     * The template leg's candidates of a scenario's rows for one domain: its own rows, the ADSL
     * rows (D9) and the stems of every row.
     */
    private LibraryTemplates.Candidates candidatesFor(String aDomain)
    {
        Map<String, Map<String, String>> own = variableMetadata.get(up(aDomain));
        Map<String, Map<String, String>> adsl = ADSL.equals(up(aDomain)) ? null
                : variableMetadata.get(ADSL);
        List<LibraryTemplates.Entry> every = new ArrayList<>();
        for (Map<String, Map<String, String>> rows : variableMetadata.values())
        {
            every.addAll(LibraryTemplates.entriesOf(rows));
        }
        return new LibraryTemplates.Candidates(
                own == null ? List.of() : LibraryTemplates.entriesOf(own),
                adsl == null ? List.of() : LibraryTemplates.entriesOf(adsl),
                LibraryTemplates.stemsOf(every));
    }


    @Override
    public Map<String, String> getVariableMetadata(String aDomain, String aVariable)
    {
        // PLAN-library-template-label-resolution (review H5): the scenario rows go through the SAME
        // template leg the product provider uses — a sidecar lists TRTxxP, as the store does, and
        // the scenario's TRT01P resolves to it with its label substituted; a stem row (*SDT)
        // governs every column that ends in it; the ADSL rows serve an ADSL variable copied into
        // another dataset (D9). Without this, every template scenario would confirm itself against
        // a row spelled like the data and never execute the leg it claims to test.
        //
        // ⚠ T2 review L3: for an ADaM standard ONLY. The product serves that leg (and its
        // label_template key) solely on the ADaM structure-keyed read, so a scenario of another
        // standard must not pass with a feature the product never serves it: its rows are read
        // verbatim, by name, as they were before the leg existed.
        if (!isAdamStandard())
        {
            Map<String, Map<String, String>> rows = variableMetadata.get(up(aDomain));
            return rows == null ? Map.of() : rows.getOrDefault(up(aVariable), Map.of());
        }
        return LibraryTemplates.resolve(aVariable, candidatesFor(aDomain));
    }


    /**
     * Whether the scenario declares an ADaM standard ({@code adamig}, or any {@code adam*} product
     * name) — the one family whose LIBRARY read the product runs through the template leg.
     */
    private boolean isAdamStandard()
    {
        return standard.toLowerCase(Locale.ROOT).startsWith("adam");
    }


    /**
     * <b>Plan 2, R11</b> — the NAME-keyed carry-over lookup, served from the same synthetic
     * {@code #library} variable-metadata map by scanning every declared domain for the name.
     *
     * <p>
     * ⛔ <b>Without this the harness would inherit the interface's empty default</b>, every
     * carry-over scenario would see "published nowhere", and a {@code noViolation} scenario would
     * pass for the wrong reason — the vacuous shape a {@code .cdt} fixture is most prone to. A
     * scenario declares the companion's published variables exactly as it declares any other
     * library metadata.
     * </p>
     */
    @Override
    public List<PublishedVariable> getPublishedVariablesByName(String aVariableName)
    {
        if (aVariableName == null || aVariableName.isEmpty())
        {
            return List.of();
        }
        String key = up(aVariableName);
        List<PublishedVariable> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, Map<String, String>>> domain : variableMetadata
                .entrySet())
        {
            Map<String, String> meta = domain.getValue().get(key);
            if (meta != null && !meta.isEmpty())
            {
                out.add(new PublishedVariable(meta.get("label"), meta.get("simpleDatatype")));
            }
        }
        return List.copyOf(out);
    }


    /**
     * CT2003 — serves the {@code library_variable_code_pair_matches} accessor from the synthetic
     * {@code #library codelist-codes} map. An undeclared (domain, variable) yields an empty map,
     * which the accessor reads as "no codelist bound" — no decision, so the rule stays silent
     * rather than firing.
     */
    @Override
    public Map<String, String> getCodelistCodeMap(String aDomain, String aVariable)
    {
        Map<String, Map<String, String>> dm = codelistCodes.get(up(aDomain));
        if (dm == null)
        {
            return Map.of();
        }
        return dm.getOrDefault(up(aVariable), Map.of());
    }


    @Override
    public List<Map<String, String>> getDomainVariables(String aDomain)
    {
        return domainVariables.getOrDefault(up(aDomain), List.of());
    }


    @Override
    public List<Map<String, String>> getModelVariables(String aDomain)
    {
        return modelVariables.getOrDefault(up(aDomain), List.of());
    }


    /**
     * EC-85 — serves a {@code get_model_filtered_variables(model_class=)} operation from the
     * synthetic {@code #library model-class-variables} map. The provider deliberately leaves
     * {@code getStandardModelVariablesForClass} at its interface default ({@code null}) so the
     * executor takes the same legacy fallback — and the same {@code --} substitution — as
     * {@code model-variables}. An undeclared class yields an empty list, which the executor turns
     * into an unusable answer (the rule SKIPs), never a vacuous empty set.
     */
    @Override
    public List<Map<String, String>> getModelVariablesForClass(String aModelClass)
    {
        return modelClassVariables.getOrDefault(up(aModelClass), List.of());
    }


    @Override
    public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
    {
        return codelistAttributes.getOrDefault(aCtPackageId, Map.of()).getOrDefault(aCtAttribute,
                List.of());
    }


    @Override
    public List<String> getPublishedCtPackages()
    {
        return publishedCtPackages;
    }


    /** Fix #147 — see {@link #standardDatasetNames}. */
    @Override
    public @Nullable List<String> getStandardDatasetNames()
    {
        return standardDatasetNames;
    }


    /** W4 — see {@link #standardVariableNames}. */
    @Override
    public @Nullable List<String> getStandardVariableNames()
    {
        return standardVariableNames;
    }


    @Override
    public Map<String, String> getDatasetMetadata(String aDomain)
    {
        return datasetMetadata.getOrDefault(up(aDomain), Map.of());
    }


    /**
     * {@code PLAN-permitted-addition-position} C10 (P9, zero radius): the <b>null-member</b> call —
     * the library / product class the production provider answers when no member name keys its
     * Define-XML tier — serves the {@code #library dataset-class} map for the CDISC domain, so
     * {@code get_permitted_column_order()}'s class gate opens in a scenario as it does in
     * production. Every member-keyed call keeps the interface default ({@code null}), so
     * {@code ReferencedDomainClass} and {@code ScopeClassLadder.classOf} (both always pass a
     * member) see no change in any scenario.
     */
    @Override
    public @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain)
    {
        if (aMemberName != null)
        {
            return getDatasetClass(aCdiscDomain);
        }
        return getDatasetMetadata(aCdiscDomain).get("className");
    }


    /** C10: the column-aware form, same zero-radius split as the two-argument one. */
    @Override
    public @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain,
            @Nullable Set<String> aActualColumns)
    {
        return getDatasetClass(aMemberName, aCdiscDomain);
    }


    @Override
    public java.util.Optional<Boolean> isCodelistExtensible(String aCodelistName)
    {
        // Empty when unknown (matches the interface contract, F-corej-ct-02) — an unresolvable
        // codelist must stay distinguishable from a real answer, never default to extensible.
        // T2fix2 (with E-L5): a codelist declared on any channel resolves, as production's
        // findCodelist does, and an undeclared flag counts extensible (the store's unpublished
        // flag) — the one rule the list read follows too.
        return getCodelist(aCodelistName).map(CodelistUnionExtensibility::of);
    }


    /**
     * G-516 (EP-D3): the union's flag over the scenario's declared codelists, by the engine's own
     * G-515 rule ({@link CodelistUnionExtensibility#of}). T2 E-L5: it follows production
     * ({@code MetadataLibraryProvider.isCodelistListExtensible}) — a member declared on any channel
     * resolves as {@link #getCodelist} serves it, and an undeclared {@code codelist-extensible}
     * flag counts extensible, as the store's unpublished flag does; empty only when a member is not
     * declared at all (fail-closed) or none is named.
     */
    @Override
    public java.util.Optional<Boolean> isCodelistListExtensible(List<String> aCodelistNames)
    {
        List<ICodeList> members = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String name : aCodelistNames)
        {
            String key = up(name);
            if (!seen.add(key))
            {
                continue;
            }
            java.util.Optional<ICodeList> member = getCodelist(key);
            if (member.isEmpty())
            {
                return java.util.Optional.empty();
            }
            members.add(member.get());
        }
        return members.isEmpty() ? java.util.Optional.empty()
                : java.util.Optional.of(CodelistUnionExtensibility.of(members));
    }


    /**
     * Builds the full {@link ICodeList} view from the four codelist channels
     * ({@code codelist-terms} / {@code codelist-term-mappings} / {@code codelist-term-ccodes} /
     * {@code codelist-meta}, plus {@code codelist-extensible}). Present only when the scenario
     * declares the codelist on at least one of them — an undeclared codelist stays
     * {@link java.util.Optional#empty()} so the engine's honest-degradation contract (an unusable
     * answer ⇒ SKIP) is exercised rather than masked.
     *
     * <p>
     * Mirrors {@code CdiscLibraryMetadataLibrary.buildCodelist}: entries come from the
     * {@code codelist-terms} list (submission values); decode defaults to {@code ""} when no
     * mapping is declared; the term concept id is {@code null} when no ccode is declared — so a
     * fixture that declares only submission values yields an empty {@code (term, code)} projection
     * and the rule SKIPs, exactly like a real library without that field.
     * </p>
     */
    @Override
    public java.util.Optional<ICodeList> getCodelist(String aCodelistName)
    {
        String key = up(aCodelistName);
        boolean declared = codelistTerms.containsKey(key) || codelistTermMappings.containsKey(key)
                || codelistTermCcodes.containsKey(key) || codelistTermSynonyms.containsKey(key)
                || codelistMeta.containsKey(key) || codelistExtensible.containsKey(key);
        if (!declared)
        {
            return java.util.Optional.empty();
        }
        Map<String, String> mappings = codelistTermMappings.getOrDefault(key, Map.of());
        Map<String, String> ccodes = codelistTermCcodes.getOrDefault(key, Map.of());
        Map<String, List<String>> synonyms = codelistTermSynonyms.getOrDefault(key, Map.of());
        List<ICodelistEntry> entries = new ArrayList<>();
        for (String term : codelistTerms.getOrDefault(key, List.of()))
        {
            entries.add(new MapBackedCodelistEntry(term, mappings.getOrDefault(term, ""),
                    ccodes.get(term), synonyms.get(term)));
        }
        Map<String, String> meta = codelistMeta.getOrDefault(key, Map.of());
        Map<String, Object> metaKeys = new LinkedHashMap<>();
        metaKeys.put(MetadataKeys.CODELIST_SUBMISSION_VALUE, key);
        if (meta.get("ccode") != null)
        {
            metaKeys.put(MetadataKeys.CODELIST_CONCEPT_ID, meta.get("ccode"));
        }
        if (meta.get("pref") != null)
        {
            metaKeys.put(MetadataKeys.CODELIST_PREFERRED_TERM, meta.get("pref"));
        }
        return java.util.Optional.of(new MapBackedCodelist(key, codelistExtensible.get(key),
                List.copyOf(entries), Collections.unmodifiableMap(metaKeys)));
    }


    /**
     * {@code PLAN-ct-class-exemption-data-rules} C6: the scenario's codelists whose
     * {@code #library codelist-meta <CL> pref="…"} preferred term reads, through the engine's own
     * {@code CodelistClass.of}, as exactly this QRS class and role — each materialised as
     * {@link #getCodelist} does (terms from {@code codelist-terms}). No new directive: the class
     * rides on the preferred term, as in the store. A codelist without a {@code pref=} never
     * matches. Ordered by codelist name, so a scenario's answer is deterministic.
     */
    @Override
    public List<ICodeList> getCodelistsOfClass(String aQrsClass, String aRole)
    {
        CodelistClass wanted = new CodelistClass(aQrsClass, java.util.Optional.of(aRole));
        List<ICodeList> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> cl : new java.util.TreeMap<>(codelistMeta)
                .entrySet())
        {
            if (CodelistClass.of(cl.getValue().get("pref")).filter(wanted::equals).isPresent())
            {
                getCodelist(cl.getKey()).ifPresent(out::add);
            }
        }
        return List.copyOf(out);
    }


    /**
     * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8): every codelist the scenario declares on any
     * codelist channel, each materialised as {@link #getCodelist} does, ordered by codelist name so
     * a scenario's answer is deterministic. No new directive: the scenario's library is its bound
     * CT, and a PK unit codelist's class rides on its {@code codelist-meta pref="…"}, as in the
     * store.
     */
    @Override
    public List<ICodeList> getBoundCtCodelists()
    {
        Set<String> names = new java.util.TreeSet<>();
        names.addAll(codelistTerms.keySet());
        names.addAll(codelistTermMappings.keySet());
        names.addAll(codelistTermCcodes.keySet());
        names.addAll(codelistTermSynonyms.keySet());
        names.addAll(codelistMeta.keySet());
        names.addAll(codelistExtensible.keySet());
        List<ICodeList> out = new ArrayList<>(names.size());
        for (String name : names)
        {
            getCodelist(name).ifPresent(out::add);
        }
        return List.copyOf(out);
    }


    /**
     * G-351 ({@code PLAN-corej-engine-sdtm-increment-gaps}, ENG-D2): the production convention over
     * the scenario's declarations — the {@code --CAT} value's term in the class's category codelist
     * ({@code QSCAT} / {@code FTCAT} / {@code CCCAT}, from {@code codelist-terms}), its synonyms
     * ({@code codelist-term-synonyms}) suffixed {@code TC} / {@code TN}, matched against
     * {@link #getCodelistsOfClass}'s lists by name. Empty for any other role or no match.
     */
    @Override
    public List<ICodeList> getCodelistsOfInstrument(String aQrsClass, String aRole,
            String aCategoryValue)
    {
        String category = LibraryLists.INSTRUMENT_CATEGORY_CODELISTS.get(aQrsClass);
        String suffix = LibraryLists.INSTRUMENT_ROLE_SUFFIXES.get(aRole);
        // review (i) L3: as strict as production — the value must be a term of the declared
        // category codelist, and the list names match exactly
        if (category == null || suffix == null || aCategoryValue.isEmpty()
                || !codelistTerms.getOrDefault(category, List.of()).contains(aCategoryValue))
        {
            return List.of();
        }
        List<String> synonyms = codelistTermSynonyms.getOrDefault(category, Map.of())
                .getOrDefault(aCategoryValue, List.of());
        List<ICodeList> ofClass = getCodelistsOfClass(aQrsClass, aRole);
        List<ICodeList> out = new ArrayList<>();
        for (String synonym : synonyms)
        {
            for (ICodeList cl : ofClass)
            {
                if ((synonym + suffix).equals(cl.getName()))
                {
                    out.add(cl);
                }
            }
        }
        return List.copyOf(out);
    }


    /**
     * G-400: the declared label; an undeclared name is not a qualifier — unless the scenario
     * declares no label at all, which serves no model ({@code Unservable}, the rule SKIPs).
     */
    @Override
    public QualifierLabel getModelQualifierLabel(String aFragment)
    {
        if (modelQualifierLabels.isEmpty())
        {
            return QualifierLabel.UNSERVABLE;
        }
        String label = modelQualifierLabels.get(aFragment);
        return label == null || label.isBlank() ? QualifierLabel.NOT_A_QUALIFIER
                : new QualifierLabel.Label(label);
    }


    /**
     * G-414 ({@code PLAN-engine-model-qualifier-fragment} FQ-D8): the declared labels inverted —
     * the one name declared with {@code aLabel}; a label declared for two or more names, or for
     * none, is not a qualifier label — unless the scenario declares no label at all, which serves
     * no model ({@code Unservable}, the rule SKIPs). ⚠ A declared line is a qualifier by
     * declaration: neither the FA usage filter nor the Topic filter applies here.
     */
    @Override
    public QualifierName getModelQualifierName(String aLabel)
    {
        if (modelQualifierLabels.isEmpty())
        {
            return QualifierName.UNSERVABLE;
        }
        Set<String> names = modelQualifierNames.getOrDefault(aLabel, Set.of());
        return names.size() == 1 && !aLabel.isBlank()
                ? new QualifierName.Name(names.iterator().next())
                : QualifierName.NOT_A_QUALIFIER_LABEL;
    }

    /** The {@link ICodeList} materialisation behind {@link #getCodelist}. */
    private record MapBackedCodelist(String name, @Nullable Boolean extensible,
            List<ICodelistEntry> entries, Map<String, Object> meta) implements ICodeList
    {

        @Override
        public String getName()
        {
            return name;
        }


        @Override
        public net.cumba.datatable.values.DataValueType getValueType()
        {
            return net.cumba.datatable.values.DataValueType.STRING;
        }


        @Override
        public List<ICodelistEntry> getEntries()
        {
            return entries;
        }


        @Override
        public @Nullable Boolean isExtensible()
        {
            return extensible;
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return meta.keySet();
        }


        @Override
        public java.util.Optional<Object> getMetaValue(String aKey)
        {
            return java.util.Optional.ofNullable(meta.get(aKey));
        }
    }


    /**
     * One term of a {@link MapBackedCodelist}. {@code synonyms} is the term's
     * {@link MetadataKeys#TERM_SYNONYMS} meta value; {@code null} (no
     * {@code codelist-term-synonyms} line) is no meta value, as {@code CdiscLibraryMetadataLibrary}
     * serves an unpublished one.
     */
    private record MapBackedCodelistEntry(String code, String decode, @Nullable String conceptId,
            @Nullable List<String> synonyms) implements ICodelistEntry
    {

        @Override
        public String getCodeValue()
        {
            return code;
        }


        @Override
        public String getDecodeValue()
        {
            return decode;
        }


        @Override
        public @Nullable String getConceptId()
        {
            return conceptId;
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return synonyms == null ? Set.of() : Set.of(MetadataKeys.TERM_SYNONYMS);
        }


        @Override
        public java.util.Optional<Object> getMetaValue(String aKey)
        {
            return MetadataKeys.TERM_SYNONYMS.equals(aKey) ? java.util.Optional.ofNullable(synonyms)
                    : java.util.Optional.empty();
        }
    }

    @Override
    public String getStandard()
    {
        return standard;
    }


    /**
     * The scenario's declared standard version. {@code RuleTestCdt.writeLibrary} and the rules
     * repo's suite factory read it, for the {@code #library} round trip and the declared
     * {@code <standard>-<version>}; an interface member again since
     * {@code PLAN-engine-tig-standard-runs} P2 (TX-D5), where the family readers read a TIG leg
     * from a provider's version.
     */
    @Override
    public String getVersion()
    {
        return version;
    }

    // ---- Introspection (for scenario round-trip) -----------------------------


    /** The {@code required-variables} declarations: domain → variable names. */
    public Map<String, List<String>> getRequiredVariablesMap()
    {
        return requiredVariables;
    }


    /** The {@code expected-variables} declarations: domain → variable names. */
    public Map<String, List<String>> getExpectedVariablesMap()
    {
        return expectedVariables;
    }


    /** The {@code column-order} declarations: domain → variable names in order. */
    public Map<String, List<String>> getColumnOrderMap()
    {
        return columnOrder;
    }


    /** The {@code model-column-order} declarations: domain → model variable names in order. */
    public Map<String, List<String>> getModelColumnOrderMap()
    {
        return modelColumnOrder;
    }


    /** The {@code custom-domain} declarations: the domains reported as custom. */
    public Set<String> getCustomDomainsSet()
    {
        return customDomains;
    }


    /** The {@code codelist-terms} declarations: codelist → term submission values. */
    public Map<String, List<String>> getCodelistTermsMap()
    {
        return codelistTerms;
    }


    /** The {@code domain-variables} declarations: domain → variable metadata maps. */
    public Map<String, List<Map<String, String>>> getDomainVariablesMap()
    {
        return domainVariables;
    }


    /** The {@code model-variables} declarations: domain → model variable metadata maps. */
    public Map<String, List<Map<String, String>>> getModelVariablesMap()
    {
        return modelVariables;
    }


    /** The {@code model-qualifier-label} declarations: name → label. */
    public Map<String, String> getModelQualifierLabelsMap()
    {
        return modelQualifierLabels;
    }


    /** The {@code model-class-variables} declarations: observation class → model variable maps. */
    public Map<String, List<Map<String, String>>> getModelClassVariablesMap()
    {
        return modelClassVariables;
    }


    /** The {@code dataset-metadata} declarations: domain → metadata key → value. */
    public Map<String, Map<String, String>> getDatasetMetadataMap()
    {
        return datasetMetadata;
    }


    /** The {@code codelist-extensible} declarations: codelist → extensible flag. */
    public Map<String, Boolean> getCodelistExtensibleMap()
    {
        return codelistExtensible;
    }


    /** The {@code codelist-term-mappings} declarations: codelist → submission value → decode. */
    public Map<String, Map<String, String>> getCodelistTermMappingsMap()
    {
        return codelistTermMappings;
    }


    /** The {@code codelist-term-ccodes} declarations: codelist → submission value → concept id. */
    public Map<String, Map<String, String>> getCodelistTermCcodesMap()
    {
        return codelistTermCcodes;
    }


    /** The {@code codelist-term-synonyms} declarations: codelist → term → synonyms. */
    public Map<String, Map<String, List<String>>> getCodelistTermSynonymsMap()
    {
        return codelistTermSynonyms;
    }


    /** The {@code codelist-attributes} declarations: CT package → attribute → values. */
    public Map<String, Map<String, List<String>>> getCodelistAttributesMap()
    {
        return codelistAttributes;
    }


    /**
     * The {@code codelist-meta} declarations: codelist → own attribute ({@code ccode},
     * {@code pref}) → value.
     */
    public Map<String, Map<String, String>> getCodelistMetaMap()
    {
        return codelistMeta;
    }


    /** The {@code variable-metadata} declarations: domain → variable → metadata key → value. */
    public Map<String, Map<String, Map<String, String>>> getVariableMetadataMap()
    {
        return variableMetadata;
    }


    /**
     * The {@code codelist-codes} declarations: domain → variable → submission value → concept id.
     */
    public Map<String, Map<String, Map<String, String>>> getCodelistCodesMap()
    {
        return codelistCodes;
    }


    /** The {@code published-ct-packages} declaration: the CT package ids, in declared order. */
    public List<String> getPublishedCtPackagesList()
    {
        return publishedCtPackages;
    }


    /** True iff this provider carries no declarations beyond default standard/version. */
    public boolean isEmpty()
    {
        return requiredVariables.isEmpty() && expectedVariables.isEmpty()
                && requiredVariablesForStructure.isEmpty() && columnOrder.isEmpty()
                && modelColumnOrder.isEmpty() && customDomains.isEmpty() && codelistTerms.isEmpty()
                && variableMetadata.isEmpty() && codelistCodes.isEmpty()
                && domainVariables.isEmpty() && modelVariables.isEmpty()
                && modelClassVariables.isEmpty() && datasetMetadata.isEmpty()
                && codelistExtensible.isEmpty() && codelistTermMappings.isEmpty()
                && codelistTermCcodes.isEmpty() && codelistTermSynonyms.isEmpty()
                && modelQualifierLabels.isEmpty() && codelistMeta.isEmpty()
                && codelistAttributes.isEmpty() && publishedCtPackages.isEmpty()
                && standardDatasetNames == null && standardVariableNames == null;
    }

    // ---- Helpers --------------------------------------------------------------


    private static String up(String aValue)
    {
        return aValue == null ? "" : aValue.toUpperCase(Locale.ROOT);
    }


    private static Map<String, Map<String, Map<String, String>>> deepCopy(
            Map<String, Map<String, Map<String, String>>> aSrc)
    {
        Map<String, Map<String, Map<String, String>>> out = new HashMap<>();
        for (var e : aSrc.entrySet())
        {
            Map<String, Map<String, String>> inner = new HashMap<>();
            for (var ie : e.getValue().entrySet())
            {
                inner.put(ie.getKey(), Map.copyOf(ie.getValue()));
            }
            out.put(e.getKey(), Collections.unmodifiableMap(inner));
        }
        return Collections.unmodifiableMap(out);
    }


    private static Map<String, List<Map<String, String>>> deepCopyList(
            Map<String, List<Map<String, String>>> aSrc)
    {
        Map<String, List<Map<String, String>>> out = new HashMap<>();
        for (var e : aSrc.entrySet())
        {
            List<Map<String, String>> list = new ArrayList<>();
            for (Map<String, String> m : e.getValue())
            {
                list.add(Map.copyOf(m));
            }
            out.put(e.getKey(), Collections.unmodifiableList(list));
        }
        return Collections.unmodifiableMap(out);
    }


    private static Map<String, Map<String, String>> deepCopyLeaf(
            Map<String, Map<String, String>> aSrc)
    {
        Map<String, Map<String, String>> out = new HashMap<>();
        for (var e : aSrc.entrySet())
        {
            out.put(e.getKey(), Map.copyOf(e.getValue()));
        }
        return Collections.unmodifiableMap(out);
    }

    // ---- Builder --------------------------------------------------------------

    /**
     * Accumulates the {@code #library} declarations of one scenario and builds the immutable
     * provider. Domain, structure, model-class and codelist keys are upper-cased on entry; a second
     * declaration under the same key replaces the first unless the method says it appends. Not
     * thread-safe.
     */
    public static final class Builder
    {

        private String standard = "test";

        private String version = "1";

        private final Map<String, List<String>> requiredVariables = new HashMap<>();

        private final Map<String, List<String>> expectedVariables = new HashMap<>();

        private final Map<String, List<String>> requiredVariablesForStructure = new HashMap<>();

        private final Map<String, List<String>> columnOrder = new HashMap<>();

        private final Map<String, List<String>> modelColumnOrder = new HashMap<>();

        private final Set<String> customDomains = new HashSet<>();

        private final Map<String, List<String>> codelistTerms = new HashMap<>();

        private final Map<String, Map<String, Map<String, String>>> variableMetadata = new HashMap<>();

        private final Map<String, Map<String, Map<String, String>>> codelistCodes = new HashMap<>();

        private final Map<String, List<Map<String, String>>> domainVariables = new HashMap<>();

        private final Map<String, List<Map<String, String>>> modelVariables = new HashMap<>();

        private final Map<String, List<Map<String, String>>> modelClassVariables = new HashMap<>();

        private final Map<String, Map<String, String>> datasetMetadata = new HashMap<>();

        private final Map<String, Boolean> codelistExtensible = new HashMap<>();

        private final Map<String, Map<String, String>> codelistTermMappings = new HashMap<>();

        private final Map<String, Map<String, String>> codelistTermCcodes = new HashMap<>();

        private final Map<String, Map<String, List<String>>> codelistTermSynonyms = new HashMap<>();

        private final Map<String, String> modelQualifierLabels = new HashMap<>();

        private final Map<String, Map<String, String>> codelistMeta = new HashMap<>();

        private final Map<String, Map<String, List<String>>> codelistAttributes = new LinkedHashMap<>();

        private final List<String> publishedCtPackages = new ArrayList<>();

        private @Nullable List<String> standardDatasetNames;

        private @Nullable List<String> standardVariableNames;

        /**
         * Sets the standard name ({@code test} by default); one starting with {@code adam} switches
         * variable-metadata reads to the ADaM template leg.
         */
        public Builder standard(String aStandard)
        {
            this.standard = aStandard;
            return this;
        }


        /**
         * Sets the standard version ({@code 1} by default), read back by
         * {@link MapBackedLibraryMetadataProvider#getVersion()}.
         */
        public Builder version(String aVersion)
        {
            this.version = aVersion;
            return this;
        }

        // ---- Simple per-domain lists ------------------------------------------


        /** Declares the domain's Required variables, served by {@code getRequiredVariables}. */
        public Builder requiredVariables(String aDomain, String... aVars)
        {
            requiredVariables.put(up(aDomain), List.of(aVars));
            return this;
        }


        /** Declares the domain's Expected variables, served by {@code getExpectedVariables}. */
        public Builder expectedVariables(String aDomain, String... aVars)
        {
            expectedVariables.put(up(aDomain), List.of(aVars));
            return this;
        }


        /**
         * Fix #368: the published Required list for an ADaM data structure, e.g.
         * {@code requiredVariablesForStructure("BASIC DATA STRUCTURE", "PARAM", "PARAMCD")}. Names
         * must be given <b>as the standard publishes them</b> — templates included ({@code TRTxxP},
         * not {@code TRT01P}) — or the scenario re-creates the very substitution the engine is
         * responsible for.
         */
        public Builder requiredVariablesForStructure(String aStructureToken, String... aVars)
        {
            requiredVariablesForStructure.put(up(aStructureToken), List.of(aVars));
            return this;
        }


        /** Declares the domain's published column order, served by {@code getColumnOrder}. */
        public Builder columnOrder(String aDomain, String... aVars)
        {
            columnOrder.put(up(aDomain), List.of(aVars));
            return this;
        }


        /**
         * Declares the model column order served by {@code getStandardModelVariables} for a table
         * of this name; an empty list answers {@code null}, as an undeclared one does.
         */
        public Builder modelColumnOrder(String aDomain, String... aVars)
        {
            modelColumnOrder.put(up(aDomain), List.of(aVars));
            return this;
        }


        /** Marks the domain as custom, so {@code isDomainCustom} answers {@code true} for it. */
        public Builder customDomain(String aDomain)
        {
            customDomains.add(up(aDomain));
            return this;
        }

        // ---- Codelists --------------------------------------------------------


        /**
         * Declares the codelist's term submission values, served by {@code getCodelistTerms} and
         * the entries of {@code getCodelist}.
         */
        public Builder codelistTerms(String aCodelistCode, String... aTerms)
        {
            codelistTerms.put(up(aCodelistCode), List.of(aTerms));
            return this;
        }


        /**
         * Declares whether the codelist is extensible, served by {@code isCodelistExtensible}
         * (which answers empty for an undeclared codelist) and by {@code getCodelist}.
         */
        public Builder codelistExtensible(String aCodelistName, boolean aExtensible)
        {
            codelistExtensible.put(up(aCodelistName), aExtensible);
            return this;
        }


        /**
         * Declares the codelist's submission value → decode map, the decodes of the
         * {@code getCodelist} entries (a term without a mapping decodes to {@code ""}). Term keys
         * are kept verbatim.
         */
        public Builder codelistTermMappings(String aCodelistName, Map<String, String> aMappings)
        {
            codelistTermMappings.put(up(aCodelistName), new LinkedHashMap<>(aMappings));
            return this;
        }


        /**
         * Declare a codelist's term submission value → NCI concept id ("C-code") map, the
         * term-conceptId channel of {@code MetadataProvider.getCodelist} (used by
         * {@code codelist_terms(level="term", returntype="code")}). Term keys are kept verbatim,
         * matching {@link #codelistTermMappings(String, Map)}.
         *
         * <p>
         * ⚠ NOT the (domain, variable)-scoped {@link #codelistCodes(String, String, Map)}, which
         * feeds only {@code getCodelistCodeMap} / CT2003.
         * </p>
         */
        public Builder codelistTermCcodes(String aCodelistName, Map<String, String> aCcodes)
        {
            codelistTermCcodes.put(up(aCodelistName), new LinkedHashMap<>(aCcodes));
            return this;
        }


        /**
         * Declare one term's CDISC synonyms, served as its {@link MetadataKeys#TERM_SYNONYMS} meta
         * value through {@code MetadataProvider.getCodelist} (the channel of
         * {@code codelist_terms(level="term", returntype="synonym")}). The codelist is case-folded,
         * the term and the synonyms are kept verbatim and in order; declaring the same term twice
         * replaces its synonyms. Served only for a term the codelist's
         * {@link #codelistTerms(String, String...)} lists — the materialised entries come from that
         * list, as in the production library.
         */
        public Builder codelistTermSynonyms(String aCodelistName, String aTerm,
                List<String> aSynonyms)
        {
            codelistTermSynonyms.computeIfAbsent(up(aCodelistName), _ -> new LinkedHashMap<>())
                    .put(aTerm, new ArrayList<>(aSynonyms));
            return this;
        }


        /**
         * Declares the model's label of the Events / Interventions qualifier {@code --<name>}
         * (G-400, {@code #library model-qualifier-label}); declaring a name twice replaces it. The
         * same lines serve {@code model_qualifier_name} inverted (G-414). ⚠ One label per name, so
         * no two-class name ({@code DECOD}, {@code LOC}, {@code MODIFY}) can be declared: a
         * two-class case runs on the real store ({@code #library-ref}).
         */
        public Builder modelQualifierLabel(String aFragment, String aLabel)
        {
            modelQualifierLabels.put(aFragment, aLabel);
            return this;
        }


        /**
         * The terms {@link #codelistTerms(String, String...)} declared for a codelist so far, or
         * {@code null} when it declared none — what the {@code .cdt} parser checks a
         * {@code codelist-term-synonyms} line against once every line is applied.
         */
        @Nullable
        List<String> declaredCodelistTerms(String aCodelistName)
        {
            return codelistTerms.get(up(aCodelistName));
        }


        /**
         * Declare one CT package's values of one attribute — what
         * {@code MetadataProvider.getCodelistAttribute(pkg, attribute)} serves, and the only input
         * of the {@code get_codelist_attributes} function ({@code CDISC-CG0288}). The package id
         * and attribute are kept verbatim; declaring the same pair twice replaces the values.
         */
        public Builder codelistAttributes(String aCtPackageId, String aCtAttribute,
                List<String> aValues)
        {
            codelistAttributes.computeIfAbsent(aCtPackageId, _ -> new LinkedHashMap<>())
                    .put(aCtAttribute, new ArrayList<>(aValues));
            return this;
        }


        /**
         * Declare a codelist's own attributes: key {@code ccode} (NCI concept id, e.g.
         * {@code C66734}) and/or key {@code pref} (NCI preferred term). The codelist's own
         * submission value is {@code aCodelistName} itself.
         */
        public Builder codelistMeta(String aCodelistName, Map<String, String> aMeta)
        {
            codelistMeta.put(up(aCodelistName), new LinkedHashMap<>(aMeta));
            return this;
        }

        // ---- Variable metadata -----------------------------------------------


        /**
         * Declares one variable's metadata row, served by {@code getVariableMetadata} and
         * {@code getPublishedVariablesByName}. Domain and variable keys are upper-cased; the row
         * gets a {@code name} entry spelled as {@code aVariable} unless it carries one. Declaring
         * the same (domain, variable) twice replaces the row.
         */
        public Builder variableMetadata(String aDomain, String aVariable,
                Map<String, String> aMetadata)
        {
            // The row keeps its own spelling as `name` when the sidecar gives none — as every
            // metadata-store row carries one — so a template written as the key (TRTxxP) keeps its
            // index markers for the template leg; the lookup key is case-folded as before.
            Map<String, String> row = new LinkedHashMap<>(aMetadata);
            row.putIfAbsent("name", aVariable);
            variableMetadata.computeIfAbsent(up(aDomain), _ -> new HashMap<>()).put(up(aVariable),
                    row);
            return this;
        }


        /**
         * CT2003 — declare the variable's bound codelist as a submission value → NCI concept id
         * map, the input {@link MetadataProvider#getCodelistCodeMap} serves. Declaring it for a
         * (domain, variable) a second time REPLACES the previous map, matching
         * {@link #variableMetadata(String, String, Map)}.
         *
         * @param aDomain
         *            the domain name (upper-cased)
         * @param aVariable
         *            the variable name (upper-cased)
         * @param aCodes
         *            submission value → concept id; keys are kept verbatim
         * @return this builder
         */
        public Builder codelistCodes(String aDomain, String aVariable, Map<String, String> aCodes)
        {
            codelistCodes.computeIfAbsent(up(aDomain), _ -> new HashMap<>()).put(up(aVariable),
                    new LinkedHashMap<>(aCodes));
            return this;
        }


        /**
         * Set the full list of domain variables (for {@code get_dataset_filtered_variables} and
         * friends). Each entry typically carries at least {@code name} and {@code role} — use
         * {@link MapBackedLibraryMetadataProvider#var(String, String)}.
         */
        public Builder domainVariables(String aDomain, List<Map<String, String>> aVariables)
        {
            List<Map<String, String>> copy = new ArrayList<>();
            for (Map<String, String> v : aVariables)
            {
                copy.add(new LinkedHashMap<>(v));
            }
            domainVariables.put(up(aDomain), copy);
            return this;
        }


        /**
         * Append a single variable entry to the domain's variable list. Handy for building up a
         * small set inline.
         */
        public Builder domainVariable(String aDomain, String aName, String aRole)
        {
            domainVariables.computeIfAbsent(up(aDomain), _ -> new ArrayList<>())
                    .add(var(aName, aRole));
            return this;
        }


        /**
         * Sets the domain's full model-variable list, served by {@code getModelVariables}; the maps
         * are copied.
         */
        public Builder modelVariables(String aDomain, List<Map<String, String>> aVariables)
        {
            List<Map<String, String>> copy = new ArrayList<>();
            for (Map<String, String> v : aVariables)
            {
                copy.add(new LinkedHashMap<>(v));
            }
            modelVariables.put(up(aDomain), copy);
            return this;
        }


        /** Appends one {@code name} / {@code role} entry to the domain's model-variable list. */
        public Builder modelVariable(String aDomain, String aName, String aRole)
        {
            modelVariables.computeIfAbsent(up(aDomain), _ -> new ArrayList<>())
                    .add(var(aName, aRole));
            return this;
        }


        /**
         * EC-85 — declare an observation class's model-variable table (class-keyed; names
         * unsubstituted). Declaring a class twice replaces its list.
         */
        public Builder modelClassVariables(String aModelClass, List<Map<String, String>> aVariables)
        {
            List<Map<String, String>> copy = new ArrayList<>();
            for (Map<String, String> v : aVariables)
            {
                copy.add(new LinkedHashMap<>(v));
            }
            modelClassVariables.put(up(aModelClass), copy);
            return this;
        }


        /**
         * Appends one {@code name} / {@code role} entry to the observation class's model-variable
         * list.
         */
        public Builder modelClassVariable(String aModelClass, String aName, String aRole)
        {
            modelClassVariables.computeIfAbsent(up(aModelClass), _ -> new ArrayList<>())
                    .add(var(aName, aRole));
            return this;
        }

        // ---- Dataset metadata -------------------------------------------------


        /** Shorthand: set only the {@code "className"} entry of the dataset metadata map. */
        public Builder datasetClass(String aDomain, String aClassName)
        {
            return datasetMetadata(aDomain, Map.of("className", aClassName));
        }


        /**
         * Declares the domain's dataset metadata, served by {@code getDatasetMetadata}; its
         * {@code className} entry also answers the null-member {@code getDatasetClass} call.
         */
        public Builder datasetMetadata(String aDomain, Map<String, String> aMetadata)
        {
            datasetMetadata.put(up(aDomain), new LinkedHashMap<>(aMetadata));
            return this;
        }

        // ---- CT packages ------------------------------------------------------


        /**
         * Fix #147 — declares the library's canonical dataset names, the list
         * {@code known_domain_only} expansion consults. Declaring it at all switches the filter
         * from "undecidable" to "decidable"; an explicitly empty declaration therefore means "the
         * library attests no domains", not "unknown".
         *
         * @param aNames
         *            the dataset names
         * @return this builder
         */
        public Builder standardDatasetNames(String... aNames)
        {
            standardDatasetNames = new ArrayList<>(List.of(aNames));
            return this;
        }


        /**
         * W4 — the union of variable names the IG standard defines, served through
         * {@link MapBackedLibraryMetadataProvider#getStandardVariableNames()} to the
         * {@code variable_names()} function. Declaring it at all (even empty) is what makes the
         * function answer; an undeclared list answers {@code null} and the rule SKIPs.
         *
         * @param aNames
         *            the variable names
         * @return this builder
         */
        public Builder standardVariableNames(String... aNames)
        {
            standardVariableNames = new ArrayList<>(List.of(aNames));
            return this;
        }


        /**
         * Replaces the published CT package ids, served in this order by
         * {@code getPublishedCtPackages}.
         */
        public Builder publishedCtPackages(String... aIds)
        {
            publishedCtPackages.clear();
            Collections.addAll(publishedCtPackages, aIds);
            return this;
        }


        /**
         * Replaces the published CT package ids, served in this order by
         * {@code getPublishedCtPackages}.
         */
        public Builder publishedCtPackages(List<String> aIds)
        {
            publishedCtPackages.clear();
            publishedCtPackages.addAll(aIds);
            return this;
        }


        /**
         * Builds an immutable provider from a copy of the declarations so far; the builder stays
         * usable.
         */
        public MapBackedLibraryMetadataProvider build()
        {
            return new MapBackedLibraryMetadataProvider(this);
        }


        private static String up(String aValue)
        {
            return aValue == null ? "" : aValue.toUpperCase(Locale.ROOT);
        }
    }
}
