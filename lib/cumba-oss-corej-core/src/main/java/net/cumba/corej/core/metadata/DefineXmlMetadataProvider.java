package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.DefineStandardReference;
import net.cumba.corej.core.exec.LibraryRead;
import net.cumba.corej.core.exec.LibraryUnavailableCause;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.QualifierLabel;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.corej.core.gen.DefineXMLProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import org.jspecify.annotations.Nullable;

/**
 * Adapts a {@link DefineXMLProvider} (direct Define-XML access, read straight from the parsed
 * Define-XML structures) to the engine's {@link MetadataProvider} contract, serving the
 * <em>define</em> level of the three-level metadata model.
 *
 * <p>
 * This is the seam that lets a {@code Define Item Metadata Check against Library Metadata} rule
 * read its {@code define_variable_*} operands <b>directly from the define.xml</b> — bypassing the
 * lossy {@code ODM → IMetadataLibrary} (datatable) conversion that drops the codelist {@code ccode}
 * and coded codes.
 * </p>
 *
 * <p>
 * An optional {@code fallback} provider (the datatable-backed
 * {@link MetadataLibraryProvider#forDefine define provider}) makes this a safe drop-in for
 * <em>every</em> define rule type, not just the item-metadata family: variable- and codelist-scope
 * reads come from the ODM (authoritative {@code role}, plus the {@code ccode} /
 * {@code codelist_coded_codes} the datatable model omits), while dataset-level and other reads
 * delegate to the fallback so rule types that need define <em>dataset</em> metadata keep working.
 * Per-variable maps are <em>merged</em> (fallback base, ODM overlay) so no datatable-only key (e.g.
 * {@code length}, {@code format}, {@code core}) is lost.
 * </p>
 *
 * <p>
 * Per-variable attribute keys are mapped from the {@code DefineXMLProvider.getVariables} vocabulary
 * to the engine's provider-key channel (the {@code MetadataAttribute.providerKey()} names): notably
 * {@code dataType}&rarr;{@code simpleDatatype} and {@code orderNumber}&rarr;{@code ordinal}. The
 * list-valued {@code codelist_coded_codes} and {@code codelist_coded_values} are carried
 * JSON-encoded (see {@link DefineMetadataListCodec}).
 * </p>
 *
 * <p>
 * <b>Delegation policy</b> ({@code PLAN-bugfix-engine-define} DX, BD5 (a), owner 2026-10-15): every
 * {@link MetadataProvider} accessor this class does not answer from the ODM is forwarded to
 * {@code fallback} — the interface default (empty / {@code null}) only when there is no fallback —
 * so the decorator never speaks for a fallback that holds the answer. The 13 Library-flavoured
 * accessors (the standard / model variable lists, the codelist readers, {@code getDatasetClass})
 * were the measured gap: no define-slot reader asks for them (the engine reads them on the LIBRARY
 * provider), so forwarding moves no answer, but the delegation guard
 * ({@code MetadataProviderDecoratorDelegationGuardTest}) is exact again. The one deliberate
 * exception is {@code getIgAbsentVariableMetadata}: it is the last tier of the LIBRARY variable
 * read and this class is only ever the DEFINE slot, so a forward would be dead code.
 * </p>
 */
public final class DefineXmlMetadataProvider implements MetadataProvider, LibraryUnavailableCause
{

    /**
     * <b>R11</b> — delegated, never answered here. A Define-XML describes the sponsor's own
     * datasets; the name-keyed carry-over lookup is a CDISC <em>Library</em> question, so
     * inheriting the empty default would silently turn every carry-over check into "no candidates".
     */
    @Override
    public List<PublishedVariable> getPublishedVariablesByName(String variableName)
    {
        return fallback != null ? fallback.getPublishedVariablesByName(variableName) : List.of();
    }

    private final DefineXMLProvider define;

    private final @Nullable MetadataProvider fallback;

    /**
     * @param aDefine
     *            the direct Define-XML provider (ODM-backed)
     * @param aFallback
     *            the datatable-backed define provider for dataset-level / other reads, or
     *            {@code null} to serve only what the ODM exposes
     */
    public DefineXmlMetadataProvider(DefineXMLProvider aDefine,
            @Nullable MetadataProvider aFallback)
    {
        this.define = aDefine;
        this.fallback = aFallback;
    }


    /** Maps one {@code getVariables} entry to the engine provider-key channel. */
    private static Map<String, String> toProviderKeys(Map<String, String> genVar)
    {
        Map<String, String> out = new LinkedHashMap<>();
        putIfPresent(out, "name", genVar.get("name"));
        putIfPresent(out, "label", genVar.get("label"));
        putIfPresent(out, "simpleDatatype", genVar.get("dataType"));
        putIfPresent(out, "length", genVar.get("length"));
        putIfPresent(out, "role", genVar.get("role"));
        putIfPresent(out, "codelist", genVar.get("codelist"));
        putIfPresent(out, "mandatory", genVar.get("mandatory"));
        putIfPresent(out, "ordinal", genVar.get("orderNumber"));
        putIfPresent(out, "ccode", genVar.get("ccode"));
        // Coded codes are a list, carried JSON-encoded; default to the empty list.
        String coded = genVar.get("codelist_coded_codes");
        out.put("codelist_coded_codes", coded != null ? coded : "[]");
        // E2 DEFINE-only accessors (plans/done/PLAN-group-b-followups.md): Origin Type,
        // Comment/Method
        // presence, and the bound codelist's external-dictionary name/version.
        putIfPresent(out, "origin_type", genVar.get("origin_type"));
        putIfPresent(out, "has_comment", genVar.get("has_comment"));
        putIfPresent(out, "has_method", genVar.get("has_method"));
        // runbook W1b DV: def:ValueListRef presence, backing var_has_value_list("DEFINE")
        putIfPresent(out, "has_value_list", genVar.get("has_value_list"));
        // PLAN-stopped-rule-engine-fixes SR1: every value-level entry documented, backing
        // var_vlm_has_method / var_vlm_has_comment / var_vlm_has_origin("DEFINE")
        putIfPresent(out, "vlm_has_method", genVar.get("vlm_has_method"));
        putIfPresent(out, "vlm_has_comment", genVar.get("vlm_has_comment"));
        putIfPresent(out, "vlm_has_origin", genVar.get("vlm_has_origin"));
        // PLAN-vlm-origin-value-accessor VO1: the value-level origin types (a list attribute),
        // backing var_vlm_origin_types("DEFINE")
        putIfPresent(out, "vlm_origin_types", genVar.get("vlm_origin_types"));
        // PLAN-vlm-unmethoded-origin-accessor VU1: the origin types of the value-level entries
        // without a method (a list attribute), backing
        // var_vlm_origin_types_without_method("DEFINE")
        putIfPresent(out, "vlm_origin_types_without_method",
                genVar.get("vlm_origin_types_without_method"));
        // PLAN-feature-engine-language EL6-VLM: the origin types of the value-level entries
        // explained by neither a method nor a comment, backing
        // var_vlm_origin_types_unexplained("DEFINE")
        putIfPresent(out, "vlm_origin_types_unexplained",
                genVar.get("vlm_origin_types_unexplained"));
        putIfPresent(out, "external_dictionary", genVar.get("external_dictionary"));
        putIfPresent(out, "external_dictionary_version", genVar.get("external_dictionary_version"));
        // EC-19 (Value Check against Define XML Variable): the variable-level ItemDef codelist
        // guard + enumerated coded values (the latter list-valued, carried JSON-encoded, defaulting
        // to the empty list like codelist_coded_codes).
        putIfPresent(out, "has_codelist", genVar.get("has_codelist"));
        // PLAN-corej-engine-gaps-send G-205 (GS2 (b)): the bound codelist lists a blank CodedValue,
        // backing var_codelist_has_blank_value("DEFINE") — the one read that sees what the lists
        // below skip (NNL §1).
        putIfPresent(out, "codelist_has_blank_value", genVar.get("codelist_has_blank_value"));
        String codedValues = genVar.get("codelist_coded_values");
        out.put("codelist_coded_values", codedValues != null ? codedValues : "[]");
        // Fix #263 (r3 tranche-0 decision lane, finding A1): the sponsor-extended terms
        // (def:ExtendedValue="Yes") OdmDefineXMLProvider emits, backing
        // var_codelist_extended_values("DEFINE"). Carried JSON-encoded, defaulting to the empty
        // list exactly like codelist_coded_values; without this the accessor resolves empty on
        // every production and #define-xml read.
        String extendedValues = genVar.get("codelist_extended_values");
        out.put("codelist_extended_values", extendedValues != null ? extendedValues : "[]");
        // Fix #123: the variable-level CodedValue -> Decode map (JSON object), defaulting to the
        // empty object so a variable with no decode-carrying codelist reads as "no expectation".
        String codeDecode = genVar.get("codelist_code_decode");
        out.put("codelist_code_decode", codeDecode != null ? codeDecode : "{}");
        // PLAN-corej-engine-pack-l-gaps P5 (EG-FSC-03): the variable-level CodedValue -> term
        // C-code
        // map (JSON object), defaulting to the empty object, backing define_variable_term_code.
        String termCodes = genVar.get("codelist_term_codes");
        out.put("codelist_term_codes", termCodes != null ? termCodes : "{}");
        return out;
    }


    private static void putIfPresent(Map<String, String> map, String key, @Nullable String value)
    {
        if (value != null)
        {
            map.put(key, value);
        }
    }


    @Override
    public List<Map<String, String>> getDomainVariables(String domain)
    {
        List<Map<String, String>> out = new ArrayList<>();
        for (Map<String, String> v : define.getVariables(domain))
        {
            out.add(toProviderKeys(v));
        }
        return out;
    }


    @Override
    public Map<String, String> getVariableMetadata(String domain, String variable)
    {
        Map<String, String> direct = declaredVariable(domain, variable);
        if (direct == null)
        {
            // Not declared in the Define-XML — defer entirely to the fallback (if any).
            return fallback != null ? fallback.getVariableMetadata(domain, variable) : Map.of();
        }
        if (fallback == null)
        {
            return direct;
        }
        // Merge: datatable base (length / format / core …) overlaid with the ODM's authoritative
        // role and the ccode / codelist_coded_codes the datatable model omits.
        Map<String, String> merged = new LinkedHashMap<>(
                fallback.getVariableMetadata(domain, variable));
        merged.putAll(direct);
        return merged;
    }


    /**
     * DS-D14 — {@link #getVariableMetadata(String, String)} with the library fallback's placed
     * read: the ODM's declaration overlays it exactly as the unplaced read's (a capability).
     */
    @Override
    public Map<String, String> getVariableMetadata(String domain, String variable,
            net.cumba.corej.core.exec.CdashPlacement placement)
    {
        Map<String, String> direct = declaredVariable(domain, variable);
        if (direct == null)
        {
            return fallback != null ? fallback.getVariableMetadata(domain, variable, placement)
                    : Map.of();
        }
        if (fallback == null)
        {
            return direct;
        }
        Map<String, String> merged = new LinkedHashMap<>(
                fallback.getVariableMetadata(domain, variable, placement));
        merged.putAll(direct);
        return merged;
    }


    /**
     * The structure-keyed read ({@code PLAN-library-template-label-resolution}), forwarded to the
     * fallback exactly as the domain-keyed read is: the ODM's declaration overlays the fallback's
     * answer, and an undeclared variable defers to it entirely. T2 review L1: a decorator that
     * inherited the interface default would answer by member name for a structure-keyed fallback —
     * empty for every non-ADSL dataset, silently. For a domain-keyed fallback the answer is the
     * domain-keyed one, as before (the interface default of the fallback forwards there).
     */
    @Override
    public Map<String, String> getVariableMetadata(IDataTable aTable, List<String> aStructures,
            List<String> aSubclasses, String aDomain, String aVariable)
    {
        if (fallback == null)
        {
            return getVariableMetadata(aDomain, aVariable);
        }
        Map<String, String> base = fallback.getVariableMetadata(aTable, aStructures, aSubclasses,
                aDomain, aVariable);
        Map<String, String> direct = declaredVariable(aDomain, aVariable);
        if (direct == null)
        {
            return base;
        }
        Map<String, String> merged = new LinkedHashMap<>(base);
        merged.putAll(direct);
        return merged;
    }


    /**
     * The structure-keyed column order, forwarded as {@link #getColumnOrder} is: the ODM's declared
     * order, else the fallback's (T2 review L1).
     */
    @Override
    public List<String> getColumnOrderForStructures(List<String> aStructures,
            List<String> aSubclasses, String aDomain)
    {
        List<String> order = declaredColumnOrder(aDomain);
        if (order.isEmpty() && fallback != null)
        {
            return fallback.getColumnOrderForStructures(aStructures, aSubclasses, aDomain);
        }
        return order;
    }


    /** The ODM's ItemDef for {@code variable} in provider keys, or {@code null} when undeclared. */
    private @Nullable Map<String, String> declaredVariable(String domain, String variable)
    {
        // The dataset's column is matched to its ItemDef by NAME, ignoring letter case (register
        // CIT §1): a lowercase paramcd reads the PARAMCD ItemDef. Codelist and decode VALUES stay
        // exact. When two ItemDefs differ only in case, an exact spelling wins, and otherwise the
        // FIRST declared — the rule VlmResolver and ExprCompiler.resolveDecodePartner follow too.
        Map<String, String> direct = null;
        Map<String, String> firstIgnoringCase = null;
        for (Map<String, String> v : define.getVariables(domain))
        {
            String name = v.get("name");
            if (variable.equals(name))
            {
                direct = toProviderKeys(v);
                break;
            }
            if (firstIgnoringCase == null && variable.equalsIgnoreCase(name))
            {
                firstIgnoringCase = v;
            }
        }
        if (direct == null && firstIgnoringCase != null)
        {
            direct = toProviderKeys(firstIgnoringCase);
        }
        return direct;
    }


    @Override
    public List<String> getColumnOrder(String domain)
    {
        List<String> order = declaredColumnOrder(domain);
        if (order.isEmpty() && fallback != null)
        {
            return fallback.getColumnOrder(domain);
        }
        return order;
    }


    /**
     * CE-Q1 — the IG's fields by core are the library's answer, never the define's: a sponsor's
     * {@code Mandatory} is not the standard's core, so this forwards to the library fallback alone
     * (empty without one).
     */
    @Override
    public List<String> getColumnOrderOfCores(String domain, Set<String> cores)
    {
        return fallback != null ? fallback.getColumnOrderOfCores(domain, cores) : List.of();
    }


    /** C-8b — the library fallback's per-call refusal (a capability: forwarded). */
    @Override
    public @Nullable String libraryReadRefusal(LibraryRead read, String domain)
    {
        return fallback != null ? fallback.libraryReadRefusal(read, domain) : null;
    }


    /** DS-D3 — the library fallback's CDASH scenario roster (a capability: forwarded). */
    @Override
    public net.cumba.corej.core.exec.CdashScenarioRoster cdashScenarioRoster()
    {
        return fallback != null ? fallback.cdashScenarioRoster()
                : net.cumba.corej.core.exec.CdashScenarioRoster.NONE;
    }


    /** DS-D14 — the library fallback's placed refusal (a capability: forwarded). */
    @Override
    public @Nullable String libraryReadRefusal(LibraryRead read, String domain,
            net.cumba.corej.core.exec.CdashPlacement placement)
    {
        return fallback != null ? fallback.libraryReadRefusal(read, domain, placement) : null;
    }


    /** DS-D14 — the declared order, else the library fallback's placed one (as the base read). */
    @Override
    public List<String> getColumnOrder(String domain,
            net.cumba.corej.core.exec.CdashPlacement placement)
    {
        List<String> declared = declaredColumnOrder(domain);
        if (!declared.isEmpty())
        {
            return declared;
        }
        return fallback != null ? fallback.getColumnOrder(domain, placement) : List.of();
    }


    /** DS-D14 — the library fallback's placed fields by core (a capability: forwarded). */
    @Override
    public List<String> getColumnOrderOfCores(String domain, Set<String> cores,
            net.cumba.corej.core.exec.CdashPlacement placement)
    {
        return fallback != null ? fallback.getColumnOrderOfCores(domain, cores, placement)
                : List.of();
    }


    private List<String> declaredColumnOrder(String domain)
    {
        // An ItemDef without a Name names no column; it is skipped, as getVariableMetadata and
        // VlmResolver skip it. A BLANK Name="" names no column either and is skipped the same way
        // (register NNL §1; PLAN-no-null-list-elements review round 2, MEDIUM-1): served, it was
        // the present "" in define_variable_names(), and FDA/PMDA-SD0054 reported it as a
        // declared variable missing from the dataset.
        return define.getVariables(domain).stream().map(v -> v.get("name"))
                .filter(n -> n != null && !n.isBlank()).toList();
    }


    @Override
    public List<String> getDatasetNames()
    {
        // The dataset (ItemGroupDef) names come straight from the ODM; fall back to the
        // datatable-backed define provider only when the ODM declares none.
        List<String> names = define.getDatasetNames();
        if (names.isEmpty() && fallback != null)
        {
            return fallback.getDatasetNames();
        }
        return names;
    }


    @Override
    public List<String> getNoDataDatasetNames()
    {
        // The def:HasNoData mark is read from the ODM only (HND-D4): the datatable-backed define
        // carries no such attribute, and when the ODM declares no ItemGroupDef (the case the
        // fallback above serves) no definition can carry the mark either.
        return define.getNoDataDatasetNames();
    }


    @Override
    public List<String> getKeyVariables(String domain)
    {
        // The Define-XML KeySequence ordering is authoritative and read straight from the ODM
        // (ItemRef @KeySequence). Fall back to the datatable-backed define provider only when the
        // ODM declares no keys for the domain.
        List<String> keys = define.getKeyVariables(domain);
        if (keys.isEmpty() && fallback != null)
        {
            return fallback.getKeyVariables(domain);
        }
        return keys;
    }


    /**
     * G-204 ({@code PLAN-corej-engine-gaps-send}): the ODM's declaration first — it resolves by
     * {@code Name} or {@code Domain}, as its {@code getKeyVariables} does — then the fallback's.
     */
    @Override
    public boolean declaresDataset(String domain)
    {
        return define.declaresDataset(domain)
                || (fallback != null && fallback.declaresDataset(domain));
    }


    /**
     * EB2 (EB-Q2 (c)): the parsed Define's {@code ItemGroupDef/@Domain} for the dataset; the
     * datatable-backed fallback is asked only when the ODM half declares nothing.
     */
    @Override
    public @Nullable String getDeclaredDatasetDomain(String datasetName)
    {
        String declared = define.getDeclaredDomain(datasetName);
        return declared != null || fallback == null ? declared
                : fallback.getDeclaredDatasetDomain(datasetName);
    }


    @Override
    public List<String> getCodelistTerms(String codelistCode)
    {
        // A CodeListItem without a CodedValue has no term to serve: OdmDefineXMLProvider leaves the
        // key out of its map, and the entry is skipped here (register NNL §1 — never a null
        // element). A BLANK CodedValue="" names no term either and is skipped the same way (review
        // round 1, S-1).
        List<String> terms = define.getCodelistTerms(codelistCode).stream()
                .map(t -> t.get("codedValue")).filter(v -> v != null && !v.isBlank()).toList();
        if (terms.isEmpty() && fallback != null)
        {
            return fallback.getCodelistTerms(codelistCode);
        }
        return terms;
    }


    /**
     * Delegated to {@code fallback}, empty when absent: the Define-XML declares no QRS class (its
     * codelists carry no NCI preferred term), so the bound CT's answer is the fallback's
     * ({@code PLAN-ct-class-exemption-data-rules} §4.2; a capability, never inherited).
     */
    @Override
    public List<ICodeList> getCodelistsOfClass(String aQrsClass, String aRole)
    {
        return fallback != null ? fallback.getCodelistsOfClass(aQrsClass, aRole) : List.of();
    }


    /**
     * Forwards to the Library fallback, empty without one (G-351; a capability, never inherited).
     */
    @Override
    public List<ICodeList> getCodelistsOfInstrument(String aQrsClass, String aRole,
            String aCategoryValue)
    {
        return fallback != null
                ? fallback.getCodelistsOfInstrument(aQrsClass, aRole, aCategoryValue)
                : List.of();
    }


    /**
     * U4 (P8): the bound CT's codelists are the Library fallback's, empty without one — the
     * Define-XML's own codelists carry no NCI preferred term (a capability, never inherited).
     */
    @Override
    public List<ICodeList> getBoundCtCodelists()
    {
        return fallback != null ? fallback.getBoundCtCodelists() : List.of();
    }


    /**
     * Forwards to the Library fallback; without one the label cannot be served (G-400): a
     * Define-XML carries no model qualifier labels.
     */
    @Override
    public QualifierLabel getModelQualifierLabel(String aFragment)
    {
        return fallback != null ? fallback.getModelQualifierLabel(aFragment)
                : QualifierLabel.UNSERVABLE;
    }


    /**
     * The model's qualifier name of a label ({@code PLAN-engine-model-qualifier-fragment} G-414): a
     * Define-XML carries no model labels, so only the library fallback answers; without one it is
     * unservable (the rule SKIPs).
     */
    @Override
    public QualifierName getModelQualifierName(String aLabel)
    {
        return fallback != null ? fallback.getModelQualifierName(aLabel) : QualifierName.UNSERVABLE;
    }


    /**
     * Forwards to the Library fallback; without one no codetable can be served (G-350): a
     * Define-XML carries no codetables.
     */
    @Override
    public net.cumba.corej.core.exec.CodetableAnswer getCodetableTerms(String aCodetable,
            String aDomain, List<String> aKeyVariables,
            net.cumba.cdisc.metadata.store.CodetableRole aRole)
    {
        return fallback != null
                ? fallback.getCodetableTerms(aCodetable, aDomain, aKeyVariables, aRole)
                : net.cumba.corej.core.exec.CodetableAnswer.NO_LOOKUP;
    }


    /**
     * Forwards to the Library fallback; without one no reference list can be served
     * (PLAN-feature-store-iso3166-countries ISO-D7): a Define-XML carries none.
     */
    @Override
    public net.cumba.corej.core.exec.ReferenceTermsAnswer getReferenceTerms(String aList)
    {
        return fallback != null ? fallback.getReferenceTerms(aList)
                : net.cumba.corej.core.exec.ReferenceTermsAnswer.NO_STORE;
    }


    @Override
    public Map<String, String> getDatasetMetadata(String domain)
    {
        // Dataset-level define metadata (class, structure, key sequence, …) is richer in the
        // datatable model; defer to it when present.
        return fallback != null ? fallback.getDatasetMetadata(domain)
                : define.getDatasetMetadata(domain);
    }


    /**
     * Fix #119 (review finding 1): the declared {@code def:Class} straight from the parsed ODM,
     * falling back to the datatable-backed provider — without this override the interface default
     * returned {@code null} and the whole declared channel (incl. {@code --define-first}) was a
     * silent no-op on the standard StudyValidationService path.
     */
    @Override
    public @Nullable String getDeclaredDatasetClass(String datasetName)
    {
        String declared = define.getDeclaredClass(datasetName);
        if (declared != null && !declared.isEmpty())
        {
            return declared;
        }
        return fallback != null ? fallback.getDeclaredDatasetClass(datasetName) : null;
    }


    /**
     * Fix #119 (review finding 1): declared {@code def:SubClass} names, ODM first then fallback.
     */
    @Override
    public List<String> getDeclaredSubClasses(String datasetName)
    {
        List<String> declared = define.getDeclaredSubClasses(datasetName);
        if (!declared.isEmpty())
        {
            return declared;
        }
        return fallback != null ? fallback.getDeclaredSubClasses(datasetName) : List.of();
    }


    /**
     * EF5 (a) ({@code PLAN-corej-engine-followups-0e}): the define's own declaration, never the
     * fallback's — {@code ds_subclass("DEFINE")} answers what the Define-XML states; {@code null}
     * when the define declares no such dataset ({@link DefineXMLProvider#declaresDataset}, the one
     * resolution G-204 gave every "does the define know this dataset" question).
     */
    @Override
    public @Nullable List<String> getDefineDeclaredSubClasses(String datasetName)
    {
        if (!define.declaresDataset(datasetName))
        {
            return null;
        }
        return define.getDeclaredSubClasses(datasetName);
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} P4 (EG-FSC-01): the define's own statement, never the
     * fallback's — the datatable-backed fallback carries no {@code def:IsNonStandard} /
     * {@code def:StandardOID}, and {@code ds_is_nonstandard("DEFINE")} answers what the Define-XML
     * states.
     */
    @Override
    public DefineStandardReference getDefineStandardReference(String datasetName)
    {
        return define.getStandardReference(datasetName);
    }


    @Override
    public List<String> getRequiredVariables(String domain)
    {
        return fallback != null ? fallback.getRequiredVariables(domain) : List.of();
    }


    @Override
    public List<String> getExpectedVariables(String domain)
    {
        return fallback != null ? fallback.getExpectedVariables(domain) : List.of();
    }

    // ⚠ Delegated for the same reason as CompanionDomainsProvider: the interface defaults say
    // "cannot answer", so a wrapper that omits them silently disables structure-keyed resolution
    // for every ADaM run that carries a define.xml.

    // ------------------------------------------------------------------
    // The 13 Library-flavoured accessors (PLAN-bugfix-engine-define DX, BD5 (a)): forwarded to the
    // fallback, the interface default when there is none. The Define-XML declares none of these.
    // ------------------------------------------------------------------


    @Override
    public @Nullable String getDatasetClass(String aDomain)
    {
        return fallback != null ? fallback.getDatasetClass(aDomain) : null;
    }


    @Override
    public Map<String, String> getCodelistCodeMap(String domain, String variable)
    {
        return fallback != null ? fallback.getCodelistCodeMap(domain, variable) : Map.of();
    }


    @Override
    public @Nullable List<String> getStandardVariableNames()
    {
        return fallback != null ? fallback.getStandardVariableNames() : null;
    }


    @Override
    public @Nullable List<String> getStandardDatasetNames()
    {
        return fallback != null ? fallback.getStandardDatasetNames() : null;
    }


    @Override
    public List<Map<String, String>> getModelVariables(String domain)
    {
        return fallback != null ? fallback.getModelVariables(domain) : List.of();
    }


    @Override
    public List<Map<String, String>> getModelVariablesForClass(String aModelClass)
    {
        return fallback != null ? fallback.getModelVariablesForClass(aModelClass) : List.of();
    }


    @Override
    public List<String> getPublishedCtPackages()
    {
        return fallback != null ? fallback.getPublishedCtPackages() : List.of();
    }


    @Override
    public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
    {
        return fallback != null ? fallback.getCodelistAttribute(aCtPackageId, aCtAttribute)
                : List.of();
    }


    @Override
    public Optional<ICodeList> getCodelist(String aCodelistName)
    {
        return fallback != null ? fallback.getCodelist(aCodelistName) : Optional.empty();
    }


    @Override
    public @Nullable List<String> getStandardModelVariables(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return fallback != null ? fallback.getStandardModelVariables(aTable, aResolver) : null;
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return fallback != null ? fallback.getStandardModelVariablesDetailed(aTable, aResolver)
                : null;
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesForClass(IDataTable aTable,
            DatasetResolver aResolver, String aModelClass)
    {
        return fallback != null
                ? fallback.getStandardModelVariablesForClass(aTable, aResolver, aModelClass)
                : null;
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return fallback != null ? fallback.getStandardVariablesDetailed(aTable, aResolver) : null;
    }


    @Override
    public boolean supportsStructureKeyedVariables()
    {
        return fallback != null && fallback.supportsStructureKeyedVariables();
    }


    /**
     * Fix #369 — delegated to {@code fallback}. With no fallback this provider is pure Define-XML
     * and has no CDISC Library behind it to have failed, so {@code false} is correct.
     */
    @Override
    public boolean isLibraryUnavailable()
    {
        return fallback != null && fallback.isLibraryUnavailable();
    }


    /** CE-D1 — the fallback's cause, as {@link #isLibraryUnavailable()} is its fact. */
    @Override
    public @Nullable String libraryUnavailableCause()
    {
        return fallback instanceof LibraryUnavailableCause withCause
                ? withCause.libraryUnavailableCause()
                : null;
    }


    /**
     * Fix #369 — the only capability method this decorator did not delegate. It is load-bearing:
     * {@code LibraryAnswerability.libraryAnswerable} uses {@code getDefineVersion() != null} as the
     * exact test for <em>"the fallback is a Define-XML library"</em>, so a wrapper inheriting the
     * {@code null} default would report "not define-backed" for a provider that is, and the
     * degraded define opt-in would silently never engage — the Fix #368 shape exactly.
     */
    @Override
    public @Nullable String getDefineVersion()
    {
        return fallback != null ? fallback.getDefineVersion() : null;
    }


    /**
     * {@code PLAN-engine-gap-define-version-accessor} (EGV-D2): the parsed ODM's
     * {@code MetaDataVersion} {@code def:DefineVersion} first, then the fallback's answer. The ODM
     * comes first because the {@code .cdt} harness binds no fallback
     * ({@code new DefineXmlMetadataProvider(parsed, null)}), so {@link #getDefineVersion()} is
     * {@code null} there; it keeps its Fix #369 meaning untouched. A blank attribute counts as
     * absent.
     */
    @Override
    public @Nullable String getBoundDefineVersion()
    {
        MetaDataVersion mdv = define.metaDataVersion();
        String odm = mdv != null ? mdv.getDefineVersion() : null;
        if (odm != null && !odm.isBlank())
        {
            return odm;
        }
        return fallback != null ? fallback.getBoundDefineVersion() : null;
    }


    /** The fallback library's version, as {@link #getStandard()} is its standard (TX-D5). */
    @Override
    public @Nullable String getVersion()
    {
        return fallback != null ? fallback.getVersion() : null;
    }


    /**
     * ⚠ Delegates the full form, subclass tokens included (see
     * {@link MetadataProvider#getRequiredVariablesForStructure(String, List)}); dropping them would
     * silently drop the dataset's subclass.
     */
    @Override
    public @Nullable List<String> getRequiredVariablesForStructure(String structureToken,
            List<String> subclassTokens)
    {
        return fallback != null
                ? fallback.getRequiredVariablesForStructure(structureToken, subclassTokens)
                : null;
    }


    @Override
    public @Nullable List<String> getExpectedVariablesForStructure(String structureToken,
            List<String> subclassTokens)
    {
        return fallback != null
                ? fallback.getExpectedVariablesForStructure(structureToken, subclassTokens)
                : null;
    }


    /** Provenance (log-only) — from the structure-keyed fallback, when one is wired. */
    @Override
    public List<String> declaredStructureKeyedProducts()
    {
        return fallback != null ? fallback.declaredStructureKeyedProducts() : List.of();
    }


    @Override
    public boolean isDomainCustom(String domain)
    {
        // The define level alone cannot decide custom-vs-standard; CDISC-CG0001's
        // domain_is_custom() resolves against the LIBRARY provider, so this is never the deciding
        // source here.
        return fallback != null && fallback.isDomainCustom(domain);
    }


    @Override
    public Optional<Boolean> isCodelistExtensible(String codelistName)
    {
        // No fallback -> unresolvable (empty), matching the F-corej-ct-02 miss contract; the
        // pre-Optional form answered `false` here, which was a third miss behaviour.
        return fallback != null ? fallback.isCodelistExtensible(codelistName) : Optional.empty();
    }


    /** G-513 (P3): the fallback's CDASH Model; without one, none is bound. */
    @Override
    public net.cumba.corej.core.exec.CdashModel cdashModel()
    {
        return fallback != null ? fallback.cdashModel() : net.cumba.corej.core.exec.CdashModel.NONE;
    }


    /**
     * G-516 (§10.1 M-b): the bound CT's answer through the fallback; no fallback ⇒ unresolvable
     * (empty), as {@link #isCodelistExtensible}.
     */
    @Override
    public Optional<Boolean> isCodelistListExtensible(List<String> codelistNames)
    {
        return fallback != null ? fallback.isCodelistListExtensible(codelistNames)
                : Optional.empty();
    }


    @Override
    public @Nullable String getStandard()
    {
        return fallback != null ? fallback.getStandard() : null;
    }

}
