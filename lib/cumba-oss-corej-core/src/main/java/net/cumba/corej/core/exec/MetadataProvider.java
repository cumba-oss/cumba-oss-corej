package net.cumba.corej.core.exec;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.metadata.store.CodetableRole;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import org.jspecify.annotations.Nullable;

/**
 * SPI for resolving CDISC Library metadata at rule execution time.
 * <p>
 * Functions like {@code required_variables()}, {@code domain_is_custom()}, and
 * {@code codelist_terms(…)} require access to the CDISC Library to look up standard variable
 * definitions, codelist values, and domain classifications.
 * </p>
 * <p>
 * Implementations read a concrete offline metadata source — since cache P4 the unified metadata
 * store ({@code StoreMetadataProviderFactory}); a validation run never reaches the network. The
 * standard and version context is set at construction time by the caller.
 * </p>
 * <p>
 * When no provider is configured, Library-dependent Operations produce a "rule skipped" result.
 * </p>
 */
public interface MetadataProvider
{

    /**
     * Fix #119: the dataset's <em>declared</em> class straight from the study metadata (the
     * Define-XML {@code def:Class} attribute/element) — no product walk, no heuristics, no curated
     * fallback. Feeds the {@code corej.defineFirst} preference of the {@code Scope.Data_Structures}
     * determination. Distinct from {@code getDatasetClass}-style resolution chains: {@code null}
     * simply means the study metadata declares nothing.
     *
     * @param datasetName
     *            the dataset (member) name, e.g. {@code ADTTE}
     * @return the declared class name verbatim, or {@code null} when undeclared/unknown
     */
    default @Nullable String getDeclaredDatasetClass(String datasetName)
    {
        return null;
    }


    /**
     * Fix #119: the dataset's declared Define-XML 2.1 {@code <def:SubClass>} names, in declaration
     * order. Feeds the {@code corej.defineFirst} preference of the {@code Scope.Subclasses}
     * determination.
     *
     * @param datasetName
     *            the dataset (member) name
     * @return the declared subclass names, or an empty list when none are declared
     */
    default List<String> getDeclaredSubClasses(String datasetName)
    {
        return List.of();
    }


    /**
     * {@code PLAN-corej-engine-followups-0e} EF5 (a): the dataset's declared {@code def:SubClass}
     * names as the <b>define itself</b> states them — the define half of
     * {@link #getDeclaredSubClasses} without a library fallback — or {@code null} when this
     * provider does not know the dataset at all. Backs {@code ds_subclass([name,] "DEFINE")}; a
     * provider that is no define (the library, a decorator) answers {@link #getDeclaredSubClasses}.
     *
     * @param datasetName
     *            the dataset (member) name
     * @return the declared subclass names (empty when none are declared), or {@code null} for a
     *         dataset the provider does not know
     */
    default @Nullable List<String> getDefineDeclaredSubClasses(String datasetName)
    {
        return getDeclaredSubClasses(datasetName);
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} P4 (EG-FSC-01, EP-D5): what the <b>define itself</b>
     * states about the dataset's standard — its Define-XML 2.1 {@code ItemGroupDef}
     * {@code def:IsNonStandard} / {@code def:StandardOID} ({@link DefineStandardReference}). Backs
     * {@code ds_is_nonstandard([name,] "DEFINE")}. A provider that is no Define-XML (the library, a
     * datatable-backed define view) cannot state it, so the default is
     * {@link DefineStandardReference#NOT_SERVED}, which SKIPs the rule — never a plausible
     * "standard". A decorator forwards it to the provider it wraps.
     *
     * @param datasetName
     *            the dataset (member) name
     * @return the define's statement, never {@code null}
     */
    default DefineStandardReference getDefineStandardReference(String datasetName)
    {
        return DefineStandardReference.NOT_SERVED;
    }


    /**
     * Returns the list of required variable names for the given domain.
     *
     * @param domain
     *            the domain name (e.g., "DM", "AE")
     * @return required variable names, or empty list if unknown
     */
    List<String> getRequiredVariables(String domain);


    /**
     * Returns the list of expected (required + expected) variable names for the given domain.
     *
     * @param domain
     *            the domain name (e.g., "DM", "AE")
     * @return expected variable names, or empty list if unknown
     */
    List<String> getExpectedVariables(String domain);


    /**
     * Whether this provider can answer {@link #getRequiredVariablesForStructure} /
     * {@link #getExpectedVariablesForStructure} — i.e. whether it is backed by a product whose
     * variable model is keyed by <b>data structure</b> rather than by domain.
     *
     * <p>
     * ADaM is the case that matters. An ADaM product's variable model is keyed by data structure
     * ({@code ADSL}, {@code BDS}, {@code TTE}), while the domain a dataset reports is its member
     * name ({@code ADSL}, {@code ADAE}, {@code ADLB}) — {@code ADSL} is the only name where the two
     * coincide. A provider returning {@code true} here must be asked by structure; the domain-keyed
     * accessors cannot answer for it and would silently return an empty list.
     * </p>
     *
     * @return {@code true} when the structure-keyed accessors are meaningful for this provider
     */
    default boolean supportsStructureKeyedVariables()
    {
        return false;
    }


    /**
     * Whether this provider's backing CDISC Library <b>could not be consulted at all</b>, as
     * distinct from being consulted and having nothing to say.
     *
     * <p>
     * <b>Fix #369.</b> The run degrades to a <em>degraded</em> provider when the Library product
     * fetch throws — the state of any run whose subscription key is missing or expired (an ordinary
     * HTTP 401), not only of a network outage. A degraded provider still answers the variable-list
     * accessors from its <em>study</em> library, and when that cannot answer either the result is
     * an empty list, {@code contains_all(cols, [])} is vacuously true and a rule that claims to
     * check the Library reports {@code SUCCESS} having never consulted it.
     * </p>
     *
     * <p>
     * ⚠ The distinction this predicate carries is <b>semantic, not merely operational</b>: a rule
     * whose {@code Description} asks for a variable the ADaM standard makes Required has not
     * answered that question if the answer came from a sponsor's Define-XML
     * {@code ItemRef/@Mandatory}. Every Library-backed function therefore maps {@code true} here to
     * its unusable-answer signal ({@code UnusableProviderAnswerException}) — a loud SKIP —
     * <b>without</b> first testing whether some other tier could have produced a value.
     * Substitution from Define-XML is available, but only as an explicit opt-in
     * ({@code -Dcorej.degradedDefineFallback=true}, default off).
     * </p>
     *
     * <p>
     * ⚠⚠ <b>Decorators must delegate this method.</b> The default means <em>"nothing is
     * wrong"</em>, so a wrapper that inherits it reports "library fine" on behalf of a provider
     * that failed and the skip silently does not happen — the exact failure mode Fix #368 lost two
     * cycles to. {@code MetadataProviderDecoratorDelegationGuardTest} holds this repo-wide.
     * </p>
     *
     * @return {@code true} when the CDISC Library could not be consulted for this run
     */
    default boolean isLibraryUnavailable()
    {
        return false;
    }


    /**
     * The published <b>Required</b> variable names for an ADaM data structure, or {@code null} when
     * this provider's product defines no such structure.
     *
     * <p>
     * ⚠⚠ {@code null} and the <b>empty list</b> mean different things, and the difference is
     * load-bearing. {@code null} is <em>"this run's product has no such structure"</em> — the
     * caller must skip the rule loudly rather than let it pass. An empty list is <em>"the structure
     * exists and requires nothing"</em>, which is a legitimate green pass: {@code adamig-1-3}'s
     * {@code TTE} genuinely has zero Required variables. Collapsing the two is how a rule that
     * cannot resolve its list reads as a rule that found nothing wrong.
     * </p>
     *
     * <p>
     * Names are returned <b>as the standard publishes them</b>, so an ADaM naming template
     * ({@code TRTxxP}) is returned verbatim. Substituting it against the dataset's actual columns
     * is the caller's job — see
     * {@link net.cumba.corej.core.gen.WildcardExpander#scopeVariableWildcardPattern}.
     * </p>
     *
     * <p>
     * {@code subclassTokens} carries the dataset's resolved ADaM subclass(es) and selects which of
     * the token's structures <b>governs</b> — see
     * {@link net.cumba.corej.core.metadata.MetadataLibraryProvider} for the precedence chain. A
     * caller with no subclass context passes {@link List#of()}, i.e. <em>"base structures
     * only"</em>. ⚑ Until 2026-09-25 a one-argument convenience overload did exactly that; it had
     * no production caller and was retired (U1 / A27), so this is the one method implementations
     * override and decorators forward.
     * </p>
     *
     * @param structureToken
     *            a structure token as produced by
     *            {@link net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector#detectAll}
     *            (e.g. {@code BASIC DATA STRUCTURE})
     * @param subclassTokens
     *            the dataset's resolved subclass tokens, most-specific first
     *            ({@link net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector#resolve});
     *            empty when the dataset has no detectable subclass, which means <b>base structures
     *            only</b>
     * @return the published Required names, or {@code null} when the structure is not in the
     *         product
     */
    default @Nullable List<String> getRequiredVariablesForStructure(String structureToken,
            List<String> subclassTokens)
    {
        return null;
    }


    /**
     * The {@code Req}+{@code Exp} counterpart of {@link #getRequiredVariablesForStructure}, with
     * the same {@code null}-versus-empty contract.
     *
     * <p>
     * ⚑ ADaM's {@code core} vocabulary is {@code Req} / {@code Cond} / {@code Perm} — there is
     * <b>no {@code Exp}</b> — so on an ADaM product this returns the same names as
     * {@link #getRequiredVariablesForStructure}. It exists so the two library-backed operations
     * stay symmetric, not because ADaM distinguishes them.
     * </p>
     *
     * <p>
     * As with the Required accessor, a caller with no subclass context passes {@link List#of()}.
     * </p>
     *
     * @param structureToken
     *            a structure token, as above
     * @param subclassTokens
     *            the dataset's resolved subclass tokens, most-specific first; empty means base
     *            structures only
     * @return the published Required+Expected names, or {@code null} when the structure is not in
     *         the product
     */
    default @Nullable List<String> getExpectedVariablesForStructure(String structureToken,
            List<String> subclassTokens)
    {
        return null;
    }


    /**
     * The declared CDISC Library products behind the structure-keyed accessors, as
     * {@code standards/...} cache keys in precedence order — <b>provenance for logs and SKIP
     * reasons only</b>, so a finding (or a skip) is traceable to the products consulted when
     * several are declared. Empty when unknown or not product-backed.
     *
     * <p>
     * ⚑ An inherited default here loses a <em>log detail</em>, never an answer — no engine decision
     * may ever branch on it. That is still not licence to inherit it: a decorator that wraps the
     * run provider must delegate it so provenance survives the wrapping.
     * </p>
     *
     * <p>
     * ⛔ <b>Phase 11 finding F6.</b> This was documented as "deliberately not a capability method in
     * {@code MetadataProviderDecoratorDelegationGuardTest}'s sense", and the two decorators that
     * consequently never delegated it were the rulespec and {@code .cdt} harnesses — so the
     * {@code Fix #369} SKIP diagnostic read {@code declared product(s) <unknown>} in exactly the
     * two places this area is debugged from. It <b>is</b> a capability method now, and the guard
     * enforces it.
     * </p>
     *
     * @return the declared product cache keys, highest precedence first; empty when unknown
     */
    default List<String> declaredStructureKeyedProducts()
    {
        return List.of();
    }


    /**
     * Returns the expected column order from the Library for the given domain.
     *
     * @param domain
     *            the domain name (e.g., "DM", "AE")
     * @return ordered list of variable names, or empty list if unknown
     */
    List<String> getColumnOrder(String domain);


    /**
     * {@code PLAN-corej-engine-cdash-metadata} CE-Q1 —
     * {@code get_column_order_from_library(core=[…])}: the IG's fields of {@code domain} whose core
     * is one of {@code cores}, in the IG's order, compared <b>verbatim</b> with the served core
     * ({@code Req} / {@code Exp} / {@code Perm} on an SDTM-family IG, {@code HR} / {@code R/C} /
     * {@code O} on a CDASH IG) and <b>not</b> intersected with the dataset's columns — so an absent
     * {@code HR} field is listed.
     *
     * <p>
     * The default filters {@link #getColumnOrder} by the core attribute (key {@code "core"}) of
     * {@link #getVariableMetadata} — correct for any domain-keyed provider; a provider that holds
     * the cores beside the order answers in one pass. ⚠ A capability: a decorator forwards it.
     * </p>
     *
     * @param domain
     *            the domain name
     * @param cores
     *            the core values to keep, exact spelling
     * @return the names, possibly empty (no field of those cores); empty too when the domain is
     *         unknown — callers decide that case from {@link #getColumnOrder} first
     */
    default List<String> getColumnOrderOfCores(String domain, Set<String> cores)
    {
        List<String> out = new java.util.ArrayList<>();
        for (String name : getColumnOrder(domain))
        {
            Map<String, String> meta = getVariableMetadata(domain, name);
            // null-safe: an immutable Set's contains(null) throws, and a field may carry no core
            String core = meta == null ? null : meta.get("core");
            if (core != null && cores.contains(core))
            {
                out.add(name);
            }
        }
        return List.copyOf(out);
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} C-8b — the per-call refusal: why this provider has
     * no answer for the library read {@code read} on {@code domain}, or {@code null} when it
     * answers. The list functions ask it before the read and SKIP the rule with the reason
     * ({@code ListFunctionSupport.library}), so a refused read never reaches a rule as an empty
     * list — while every other read of the same provider still answers (the provider-global SKIP is
     * {@link #isLibraryUnavailable()}).
     *
     * <p>
     * The default refuses nothing. ⚠ A capability: a decorator that inherited it would answer, on
     * behalf of a CDASH provider, the core obligations it refuses — so every decorator forwards it.
     * </p>
     *
     * @param read
     *            the read about to be made
     * @param domain
     *            the dataset's CDISC domain code
     * @return the reason (lower-case start, no final stop), or {@code null}
     */
    default @Nullable String libraryReadRefusal(LibraryRead read, String domain)
    {
        return null;
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} DS-D3 — the bound CDASH IG's scenarios by domain,
     * which {@code Scope.Scenarios} is judged against and a dataset is placed in
     * ({@link CdashPlacement}). The default — every provider that binds no CDASH IG — is
     * {@link CdashScenarioRoster#NONE}: a scenario-scoped rule SKIPs there.
     *
     * <p>
     * ⚠ A capability: a decorator that inherited the default would hide a CDASH provider's roster
     * and SKIP every scenario-scoped rule — so every decorator forwards it.
     * </p>
     *
     * @return the roster; never {@code null}
     */
    default CdashScenarioRoster cdashScenarioRoster()
    {
        return CdashScenarioRoster.NONE;
    }


    /**
     * G-513 ({@code PLAN-corej-engine-pack-l-gaps} P3, EP-D1) — the CDASH Model the bound CDASH
     * IG's {@code modelHref} names, as the store holds it ({@link CdashModel}); the default — every
     * provider that binds no CDASH IG — is {@link CdashModel#NONE}, which SKIPs the Model reads. ⚠
     * A capability: a decorator that inherited the default would hide a CDASH provider's Model and
     * SKIP every {@code cdash_model_*} read, so decorators forward it.
     *
     * @return the bound Model, or an unbound one carrying the reason
     */
    default CdashModel cdashModel()
    {
        return CdashModel.NONE;
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} DS-D14 —
     * {@link #libraryReadRefusal(LibraryRead, String)} for a dataset with a known
     * {@link CdashPlacement}: a CDASH provider lifts the {@link LibraryRead#DOMAIN_FIELDS} refusal
     * of a scenario-only domain when the dataset is placed in exactly one of its scenarios (the
     * scenario's field table answers), and names the ambiguity when it is placed in two or more.
     * The default ignores the placement.
     *
     * <p>
     * ⚠ A capability, forwarded by every decorator (as the two-argument form).
     * </p>
     *
     * @param read
     *            the read about to be made
     * @param domain
     *            the dataset's CDISC domain code
     * @param placement
     *            the dataset's scenario placement
     * @return the reason, or {@code null}
     */
    default @Nullable String libraryReadRefusal(LibraryRead read, String domain,
            CdashPlacement placement)
    {
        return libraryReadRefusal(read, domain);
    }


    /**
     * DS-D14 — {@link #getColumnOrder(String)} of a placed dataset: a scenario-only CDASH domain's
     * order is its one placed scenario's. The default ignores the placement. A capability.
     *
     * @param domain
     *            the domain code
     * @param placement
     *            the dataset's scenario placement
     * @return the order
     */
    default List<String> getColumnOrder(String domain, CdashPlacement placement)
    {
        return getColumnOrder(domain);
    }


    /**
     * DS-D14 — {@link #getColumnOrderOfCores(String, Set)} of a placed dataset. The default ignores
     * the placement. A capability.
     *
     * @param domain
     *            the domain code
     * @param cores
     *            the core values
     * @param placement
     *            the dataset's scenario placement
     * @return the fields of those cores, in order
     */
    default List<String> getColumnOrderOfCores(String domain, Set<String> cores,
            CdashPlacement placement)
    {
        return getColumnOrderOfCores(domain, cores);
    }


    /**
     * DS-D14 — {@link #getVariableMetadata(String, String)} of a placed dataset: a scenario-only
     * CDASH domain's variable answers from its one placed scenario's field (core, label, codelist).
     * The default ignores the placement. A capability.
     *
     * @param domain
     *            the domain code
     * @param variable
     *            the variable name
     * @param placement
     *            the dataset's scenario placement
     * @return the attributes; empty when none
     */
    default Map<String, String> getVariableMetadata(String domain, String variable,
            CdashPlacement placement)
    {
        return getVariableMetadata(domain, variable);
    }

    /**
     * One published occurrence of a variable NAME somewhere in a CDISC Library product: the domain
     * that publishes it, plus the two attributes the Library actually carries for it.
     *
     * <p>
     * ⛔ <b>Only label and data type — the Library publishes NO format and NO length.</b> Measured
     * 2026-08-28 across {@code variables_metadata.pkl} and {@code standards_details.pkl}: a
     * variable's complete attribute set is {@code _links, core, describedValueDomain, description,
     * label, name, ordinal, role, simpleDatatype, valueList}. A "same label, type and format"
     * comparison is therefore impossible against the Library; format would need Define-XML.
     * </p>
     *
     * <p>
     * ⚠ <b>{@code core} and {@code role} are deliberately absent.</b> Across the 24 repeated names
     * in SDTMIG 3.4 they disagree between domains in 54% and 38% of cases respectively — per-domain
     * variation is the norm there, not an anomaly, so comparing them would be pure noise.
     * </p>
     *
     * @param label
     *            the published label
     * @param dataType
     *            the published {@code simpleDatatype}
     */
    record PublishedVariable(@Nullable String label, @Nullable String dataType)
    {
    }

    /**
     * <b>R11</b> — every published occurrence of a variable NAME across this provider's product,
     * regardless of domain. The name-keyed counterpart of the domain-keyed
     * {@link #getVariableMetadata(String, String)}.
     *
     * <p>
     * ⭐ <b>Why name-keyed and not "add SDTMIG as a peer standard".</b> Every ordinary variable
     * lookup is domain-keyed, and an ADaM dataset's domain is {@code ADAE}/{@code ADSL} — never an
     * SDTM domain — so a peer SDTM product would simply sit unread. Worse, ADaM runs build the
     * provider with no SDTM slot, so filling it flips {@code getRequiredVariables} /
     * {@code getExpectedVariables} / {@code getColumnOrder} onto {@code buildResolvedSdtm(domain)},
     * which for an ADaM name reaches the custom-domain sniffer and returns empty.
     * </p>
     *
     * <p>
     * ⚑ The default is an empty list, so only a provider that actually has a companion product
     * answers. An empty answer is the <b>not-applicable</b> case, not a failure: ADaM-native names
     * ({@code PARAMCD}, {@code AVAL}, {@code TRTP}, …) have no SDTM counterpart at all, and
     * measured, only 10 of 332 {@code adamig-1-3} variables do.
     * </p>
     *
     * @param variableName
     *            the variable name, e.g. {@code AETERM}
     * @return every occurrence, in domain order; empty when the name is published nowhere
     */
    default List<PublishedVariable> getPublishedVariablesByName(String variableName)
    {
        return List.of();
    }


    /**
     * Returns the KEY variable names for the given domain, ordered by their {@code KeySequence}
     * (Define-XML) / key-sequence attribute. Only the Define provider serves a meaningful ordering;
     * the default is an empty list so Library / datatable providers need not implement it. Backs
     * the {@code define_key_variables} operation (T2-residual).
     *
     * @param domain
     *            the domain name (e.g., "DM", "LB")
     * @return ordered list of key variable names, or empty list if unknown / not applicable
     */
    default List<String> getKeyVariables(String domain)
    {
        return List.of();
    }


    /**
     * Returns the set of dataset (domain) names the study Define-XML declares (the
     * {@code MetaDataVersion}'s {@code ItemGroupDef} names). Only the Define provider serves a
     * meaningful list; the default is an empty list so Library / datatable providers need not
     * implement it. Backs the {@code define_dataset_names} operation (T2-residual).
     *
     * @return the declared dataset names, or empty list if unknown / not applicable
     */
    default List<String> getDatasetNames()
    {
        return List.of();
    }


    /**
     * {@code PLAN-engine-gap-define-has-no-data} (EG-2): the names of the dataset definitions the
     * study Define-XML marks {@code def:HasNoData="Yes"} — planned datasets without records, so
     * without a file (Define-XML 2.1 §5.3.11). Backs {@code define_no_data_dataset_names()}. Only
     * the Define provider serves a meaningful list, and only from the parsed ODM: the default is an
     * empty list, which is also the answer of the datatable-backed define conversion
     * ({@code MetadataLibraryProvider.forDefine}) when it stands alone on the degraded path (the
     * Define-XML could not be parsed directly) — there it serves no {@link #getDatasetNames()}
     * either, so the two lists agree (HND-D13).
     *
     * @return the marked dataset names, or empty list if none / not applicable
     */
    default List<String> getNoDataDatasetNames()
    {
        return List.of();
    }


    /**
     * {@code PLAN-corej-engine-gaps-send} G-204: whether the study Define-XML declares the dataset
     * — by {@code Name} or by {@code Domain}, the resolution {@link #getKeyVariables} uses. It is
     * what lets {@code define_key_variables()} answer the <em>empty</em> list for a declared
     * dataset without a {@code KeySequence} (a real answer, register NNL) and still SKIP for a
     * dataset the Define does not know. Only a Define provider answers {@code true}; the default is
     * {@code false} so Library / datatable providers need not implement it. The datatable-backed
     * define conversion ({@code MetadataLibraryProvider.forDefine}) is the ODM provider's fallback
     * inside {@code DefineXmlMetadataProvider} — the ODM half answers first — but when the
     * Define-XML could not be parsed directly it stands ALONE ({@code StudyValidationService}:
     * {@code datatableDefine} is then the define provider) and answers {@code false} for every
     * dataset, so a declared, keyless dataset SKIPs {@code define_key_variables()} on that degraded
     * path (the conversion carries no declaration list to answer from).
     *
     * <p>
     * ⚠⚠ <b>Decorators must delegate this method.</b> The default means "not declared", and a
     * decorator that inherits it turns every declared-but-keyless dataset back into a SKIP on
     * behalf of the Define it wraps ({@code MetadataProviderDecoratorDelegationGuardTest}).
     * </p>
     *
     * @param datasetName
     *            the dataset (member) name, e.g. {@code LB} or {@code LBCH}
     * @return {@code true} when the Define-XML declares the dataset
     */
    default boolean declaresDataset(String datasetName)
    {
        return false;
    }


    /**
     * {@code PLAN-bugfix-engine-leftovers} EB2 (ruling EB-Q2 (c), 2026-10-24): the domain the study
     * Define-XML declares for the dataset named {@code datasetName} — its {@code ItemGroupDef}'s
     * {@code Domain} attribute ({@code FACE} → {@code FA}) — or {@code null}. It is what lets a
     * zero-row or DOMAIN-less split member resolve to its domain
     * ({@code CdiscDomainResolver.cdiscDomainOf(IDataTable, DatasetResolver)}) when a Define is
     * attached; without one the member stays unresolved — never a guess from the name. Only a
     * Define provider answers; the default is {@code null}.
     *
     * <p>
     * ⚠⚠ <b>Decorators must delegate this method.</b> The default means "not declared", and a
     * decorator that inherits it hides the Define it wraps: the member falls back to its name and
     * {@code ds_exists("FA")} answers absent again
     * ({@code MetadataProviderDecoratorDelegationGuardTest}).
     * </p>
     *
     * @param datasetName
     *            the dataset (member) name, e.g. {@code FACE}
     * @return the declared domain, or {@code null}
     */
    default @Nullable String getDeclaredDatasetDomain(String datasetName)
    {
        return null;
    }


    /**
     * EC-13 — the union of variable NAMES across every dataset the run's IG standard defines (Java
     * mirror of the Python reference engine's {@code variable_names} operation). Only the
     * CDISC-Library product provider serves a meaningful list; the default is {@code null} so other
     * providers signal "not available" — the {@code variable_names()} function then SKIPs the rule.
     * Backs the {@code variable_names()} function.
     *
     * @return the order-preserving union of standard variable names, or {@code null} when no
     *         product is configured / the library is unavailable
     */
    default @Nullable List<String> getStandardVariableNames()
    {
        return null;
    }


    /**
     * EC-14 layer (i) — the canonical union of standard dataset (domain) NAMES: the IG standard's
     * datasets unioned with the SDTM Model product's datasets (Java mirror of the Python reference
     * engine's {@code standard_domains} operation). Only the CDISC-Library product provider serves
     * a meaningful list; the default is {@code null} so other providers signal "not available" —
     * the {@code standard_domains()} function then SKIPs the rule. Backs the
     * {@code standard_domains()} function.
     *
     * @return the order-preserving union of standard dataset names, or {@code null} when no product
     *         is configured / the library is unavailable
     */
    default @Nullable List<String> getStandardDatasetNames()
    {
        return null;
    }


    /**
     * Returns whether a domain is custom (not defined in the standard).
     *
     * @param domain
     *            the domain name
     * @return {@code true} if the domain is custom
     */
    boolean isDomainCustom(String domain);


    /**
     * Returns the codelist terms for a given codelist code.
     *
     * @param codelistCode
     *            the codelist code (e.g., "C66734")
     * @return list of term values, or empty list if unknown
     */
    List<String> getCodelistTerms(String codelistCode);


    /**
     * The named codelist as a full {@link ICodeList} — its own attributes riding as meta keys
     * ({@code MetadataKeys.CODELIST_SUBMISSION_VALUE} / {@code CODELIST_CONCEPT_ID} /
     * {@code CODELIST_PREFERRED_TERM}) and its terms as {@code ICodelistEntry} instances
     * ({@code getCodeValue()} = submission value, {@code getDecodeValue()} = NCI preferred term,
     * {@code getConceptId()} = NCI C-code). This is what lets {@code LibraryLists}'
     * {@code codelist_terms} honour every {@code (level, returntype)} shape of the
     * {@code codelist_terms} operation rather than always answering term submission values.
     *
     * <p>
     * ⚠ <b>The default must degrade honestly, not guess.</b> A default that derived the richer view
     * from {@link #getCodelistTerms} would answer five of the six shapes wrongly — C-codes
     * requested, submission values served — which is exactly the defect the accessor exists to fix,
     * relocated into the fallback. So the default returns {@link Optional#empty()}, the executor
     * keeps serving the one shape {@code getCodelistTerms} proves
     * ({@code level="term", returntype="value"}) without this accessor, and every other shape on a
     * provider without a real implementation is an unusable answer — the rule SKIPs loudly instead
     * of validating against the wrong representation.
     * </p>
     *
     * @param aCodelistName
     *            the codelist submission value or NCI C-code (e.g., "DOMAIN", "C66734")
     * @return the codelist, or empty when this provider cannot supply the richer view
     */
    default Optional<ICodeList> getCodelist(String aCodelistName)
    {
        return Optional.empty();
    }


    /**
     * The codelists of the run's bound CT whose CDISC QRS class and role ({@code CodelistClass},
     * read from the NCI preferred term {@code MetadataKeys.CODELIST_PREFERRED_TERM}) equal the
     * arguments, in CT order — e.g. {@code ("Clinical Classification", "Test Code")} answers every
     * instrument's Test Code list. Backs {@code ct_class_terms(ct_class=, ct_role=)}.
     *
     * <p>
     * ⚠ A <b>capability</b>: empty when no CT is bound, when none matches, or when this provider
     * has no lookup. Empty is an answer, never a SKIP — so a provider (or a decorator) without the
     * lookup makes a class exemption never apply and the rule fires as before (the conservative
     * direction; {@code PLAN-ct-class-exemption-data-rules} CC1, T2). A decorator must forward it.
     * </p>
     *
     * @param aQrsClass
     *            the QRS class ({@code Clinical Classification}, {@code Questionnaire},
     *            {@code Functional Test})
     * @param aRole
     *            the role ({@code Test Code}, {@code Test Name}, {@code Original Response},
     *            {@code Character Response}, {@code Category})
     * @return the matching codelists, possibly empty, never {@code null}
     */
    default List<ICodeList> getCodelistsOfClass(String aQrsClass, String aRole)
    {
        return List.of();
    }


    /**
     * The codelists of the run's bound CT that hold <b>one instrument's</b> codes of a QRS class
     * and role — e.g. {@code ("Questionnaire", "Test Code", "PHQ-9")} answers the PHQ-9 Test Code
     * list only. Backs {@code ct_class_terms(ct_class=, ct_role=, instrument=)}
     * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-351, ENG-D2): the {@code --CAT} value is
     * looked up in the class's category codelist ({@code QSCAT} / {@code FTCAT} / {@code CCCAT}),
     * and the term's CDISC synonyms name the instrument's lists ({@code <synonym>TC} for Test Code,
     * {@code <synonym>TN} for Test Name) among {@link #getCodelistsOfClass} of that class and role.
     *
     * <p>
     * ⚠ A <b>capability</b>, as {@link #getCodelistsOfClass}: empty when no CT is bound, when the
     * category value is no term of the category codelist (a sponsor instrument), when no synonym
     * names a list of the class and role (the CT irregularity {@code FACT-ICM V4}, ENG-D3), or when
     * this provider has no lookup. Empty is an answer, never a SKIP. ⚠ An answer, not a pass: an
     * unguarded {@code X not in ct_class_terms(…, instrument=…)} FIRES on an empty list, so a rule
     * guards with the list-emptiness form ({@code not empty($b) and X not in $b}); only a guarded
     * rule finds nothing for such a record (review (i) M1). Only the Test Code and Test Name roles
     * are served (ENG-D2; any other role is a load error at the expression surface). A decorator
     * must forward it.
     * </p>
     *
     * @param aQrsClass
     *            the QRS class ({@code Clinical Classification}, {@code Questionnaire},
     *            {@code Functional Test})
     * @param aRole
     *            the role ({@code Test Code} or {@code Test Name})
     * @param aCategoryValue
     *            the record's {@code --CAT} value, compared exactly
     * @return the instrument's codelists, possibly empty, never {@code null}
     */
    default List<ICodeList> getCodelistsOfInstrument(String aQrsClass, String aRole,
            String aCategoryValue)
    {
        return List.of();
    }


    /**
     * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8, EP-Q2 (a)) — every codelist of the run's
     * <b>bound</b> CT, in CT order, each as {@link #getCodelist} serves it (its attributes as meta
     * keys, its terms as entries). Backs {@code pk_unit_terms(normalization=)}, which enumerates
     * the PK unit codelists from the bound CT instead of naming them. No CT bound ⇒ empty, so no
     * "newest package" can leak in (memory <i>bound CT only</i>).
     *
     * <p>
     * ⚠⚠ <b>No silent default.</b> The default throws, as {@link #isCodelistListExtensible}'s: an
     * inherited empty answer would SKIP every read over it on every run a decorator wraps (the Fix
     * #368 shape), so a decorator must forward this method and a leaf that serves codelists must
     * implement it.
     * </p>
     *
     * @return the bound CT's codelists, possibly empty, never {@code null}
     * @throws UnsupportedOperationException
     *             from a provider that does not serve the read
     */
    default List<ICodeList> getBoundCtCodelists()
    {
        throw new UnsupportedOperationException(getClass().getName()
                + " does not serve getBoundCtCodelists (U4): a decorator must forward it");
    }


    /**
     * The label of the SDTM model's Events or Interventions qualifier {@code --<name>} for the
     * run's bound IG — what an FA record whose {@code FATESTCD} borrows that qualifier must carry
     * as {@code FATEST} (SDTMIG FA; backs {@code model_qualifier_label(<name>)},
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-400, ENG-D7 / ENG-D8). Only a root the FA
     * domain may use answers ({@code UsageRestrictions.allowsDomain("FA", FINDINGS ABOUT)}); a
     * fragment whose Events and Interventions roots carry <b>different</b> labels ({@code DECOD},
     * {@code LOC}, {@code MODIFY}) is {@link QualifierLabel.NotAQualifier}: the record's claim
     * cannot be decided against one label. The Topic variables {@code --TERM} / {@code --TRT} are
     * no qualifiers ({@code PLAN-engine-model-qualifier-fragment} FQ-D16): their names are
     * {@link QualifierLabel.NotAQualifier}.
     *
     * <p>
     * ⚠ Three states, never {@code null}: a label; not a qualifier (incl. the two-class
     * disagreement), which the function answers as a MissingValue; and
     * {@link QualifierLabel.Unservable} — no model product bound, or this provider has no lookup —
     * which SKIPs the rule. The default is {@code Unservable}, so a provider without the lookup
     * SKIPs loudly instead of reading as "no finding". A decorator must forward it.
     * </p>
     *
     * @param aFragment
     *            the qualifier's name without its {@code --} prefix (e.g. {@code SEV})
     * @return the three-state answer, never {@code null}
     */
    default QualifierLabel getModelQualifierLabel(String aFragment)
    {
        return QualifierLabel.UNSERVABLE;
    }


    /**
     * The reverse of {@link #getModelQualifierLabel}: the name of the SDTM model's Events or
     * Interventions qualifier whose label {@code aLabel} is, for the run's bound IG — what an FA
     * record whose {@code FATEST} is that label must carry as {@code FATESTCD} (SDTMIG FA; backs
     * {@code model_qualifier_name(<label>)}, {@code PLAN-engine-model-qualifier-fragment} G-414).
     * The same walk as the forward: only a root the FA domain may use answers
     * ({@code UsageRestrictions.allowsDomain("FA", FINDINGS ABOUT)}), and the Topic variables
     * {@code --TERM} / {@code --TRT} are no qualifiers (FQ-D16). The label is compared exactly
     * (FQ-D4). A label carried by two or more different qualifiers is
     * {@link QualifierName.NotAQualifierLabel} (FQ-D3); a two-class qualifier ({@code DECOD},
     * {@code LOC}, {@code MODIFY}) answers for each of its class labels, because each names that
     * one qualifier.
     *
     * <p>
     * ⚠ Three states, never {@code null}: a name; not a qualifier label, which the function answers
     * as a MissingValue; and {@link QualifierName.Unservable} — no model product bound, or this
     * provider has no lookup — which SKIPs the rule. The default is {@code Unservable}, so a
     * provider without the lookup SKIPs loudly instead of reading as "no finding". A decorator must
     * forward it.
     * </p>
     *
     * @param aLabel
     *            the label (e.g. {@code Severity/Intensity})
     * @return the three-state answer, never {@code null}
     */
    default QualifierName getModelQualifierName(String aLabel)
    {
        return QualifierName.UNSERVABLE;
    }


    /**
     * The terms a CDISC codetable pairs with each key tuple of one domain
     * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350; backs
     * {@code codetable_terms(codetable=, key=, role=)}): the codetable the user seeded into the
     * metadata store, in the edition in force for the run's bound CT (ENG-Q4 (a)), restricted to
     * the pairings of {@code aRole} whose codelist is non-extensible in the bound CT (contract
     * (c)).
     *
     * <p>
     * ⚠ <b>One answer per (rule, dataset)</b> — the caller asks once and looks rows up in the
     * answer (owner: performance first). Never {@code null}: {@link CodetableAnswer.Pairings} or
     * {@link CodetableAnswer.Unservable} (a SKIP with its reason, ENG-D23). The default is
     * {@link CodetableAnswer#NO_LOOKUP}, so a provider without the lookup SKIPs loudly. A decorator
     * must forward it.
     * </p>
     *
     * @param aCodetable
     *            the codetable id, upper case ({@code CodetableIds.KNOWN})
     * @param aDomain
     *            the current dataset's domain
     * @param aKeyVariables
     *            the key variables in the rule's {@code key=} order (domain-resolved)
     * @param aRole
     *            {@link CodetableRole#RESULT} or {@link CodetableRole#UNIT}
     * @return the answer, never {@code null}
     */
    default CodetableAnswer getCodetableTerms(String aCodetable, String aDomain,
            List<String> aKeyVariables, CodetableRole aRole)
    {
        return CodetableAnswer.NO_LOOKUP;
    }


    /**
     * The codes of one reference list the metadata store ships
     * ({@code PLAN-feature-store-iso3166-countries} ISO-D7; backs {@code reference_terms(list=)}):
     * today {@code ISO3166-1-ALPHA3}, the ISO 3166-1 alpha-3 code elements (E17). Not CDISC CT and
     * not version-selected (ISO-D9): one shipped edition.
     *
     * <p>
     * Never {@code null}: the codes, or the reason none can be served (the store holds no list of
     * that id — re-seed; a newer build wrote the part — upgrade; ISO-D8). The default is
     * {@link ReferenceTermsAnswer#NO_STORE}. ⚠ A decorator must forward it (the delegation guards
     * list it).
     * </p>
     *
     * @param aList
     *            the list id, a member of {@code LibraryLists.REFERENCE_LISTS}
     * @return the answer, never {@code null}
     */
    default ReferenceTermsAnswer getReferenceTerms(String aList)
    {
        return ReferenceTermsAnswer.NO_STORE;
    }


    /**
     * Returns variable metadata (type, role, label, etc.) for a specific variable in a domain.
     *
     * @param domain
     *            the domain name
     * @param variable
     *            the variable name
     * @return metadata as key-value pairs, or empty map if unknown
     */
    Map<String, String> getVariableMetadata(String domain, String variable);


    /**
     * {@code PLAN-library-template-label-resolution} — the <b>structure-keyed</b> variable read,
     * the first tier of the LIBRARY-level read ({@code ExprCompiler.libraryVariableMetadata}) when
     * {@link #supportsStructureKeyedVariables()} holds. An ADaM product's variable model is keyed
     * by data structure, and only a dataset literally named {@code ADSL} ever reached it through
     * the domain-keyed {@link #getVariableMetadata(String, String)}: measured on two pilot ADaM
     * studies, 0 of 460 non-ADSL columns resolved. The caller derives {@code aStructures} and
     * {@code aSubclasses} with {@code AdamStructureContext} — the one derivation the
     * {@code Scope.Data_Structures} gate and the core-variable walks use, Define-XML declaration
     * first — so the read can never answer against a structure the rule was not admitted under.
     *
     * <p>
     * A product-backed implementation resolves, in order: the column's literal name in the
     * governing structure, an index template there ({@code TRT01P} → {@code TRTxxP}, label
     * substituted), the ADSL structure's literal / template (D9 — an ADSL variable copied into a
     * BDS or OCCDS dataset), then the longest published {@code *}-stem; see
     * {@code net.cumba.cdisc.metadata.store.standards.LibraryTemplates} for what each answer
     * carries. The default delegates to the domain-keyed read, which is the whole answer for a
     * domain-keyed (SDTM) provider; a decorator over a structure-keyed provider must forward it.
     * </p>
     *
     * @param aTable
     *            the dataset whose variable is read
     * @param aStructures
     *            the dataset's structure tokens, most specific first (never empty)
     * @param aSubclasses
     *            the dataset's resolved subclass tokens, most specific first; may be empty
     * @param aDomain
     *            the dataset's member name — the key the domain-keyed fallback uses
     * @param aVariable
     *            the variable name
     * @return the resolved attributes, or an empty map — never {@code null}
     */
    default Map<String, String> getVariableMetadata(IDataTable aTable, List<String> aStructures,
            List<String> aSubclasses, String aDomain, String aVariable)
    {
        return getVariableMetadata(aDomain, aVariable);
    }


    /**
     * {@code PLAN-library-template-label-resolution} — the structure-keyed counterpart of
     * {@link #getColumnOrder(String)} for {@code get_column_order_from_library()}: the published
     * variable names of the dataset's governing structure(s), in the standard's own order, names
     * <b>as published</b> (a template such as {@code TRTxxP} verbatim — the caller substitutes it
     * against the dataset's columns, as the core-variable walks do). The default delegates to the
     * domain-keyed order; a decorator over a structure-keyed provider must forward it.
     *
     * @param aStructures
     *            the dataset's structure tokens, most specific first
     * @param aSubclasses
     *            the dataset's resolved subclass tokens, most specific first; may be empty
     * @param aDomain
     *            the dataset's CDISC domain / member name — the key of the domain-keyed fallback
     * @return the ordered published names, or an empty list when no structure resolves
     */
    default List<String> getColumnOrderForStructures(List<String> aStructures,
            List<String> aSubclasses, String aDomain)
    {
        return getColumnOrder(aDomain);
    }


    /**
     * {@code PLAN-library-var-custom-domains} — the <b>last</b> tier of the LIBRARY-level variable
     * read ({@code ExprCompiler.libraryVariableMetadata}): asked only after every
     * {@link #getVariableMetadata} tier (member name, CDISC domain, bare domain) answered nothing,
     * and only with the dataset in hand. It answers for a dataset whose domain the run's IG does
     * <b>not</b> define (a sponsor domain, or a standard domain the IG leaves out), from the SDTM
     * model row of the class the scope matcher gives the dataset — and only the attributes the
     * model is the authority for there: {@code name}, {@code simpleDatatype} and {@code role}.
     * Never a label (a sponsor may adjust it, and the model's class-level label is not the one the
     * standard expects), never a codelist or core designation (IG attributes the model does not
     * carry), never the class ordinal.
     *
     * <p>
     * ⚠ LIBRARY only: a Define-XML declares its own variables per dataset file, so no DEFINE
     * provider implements this. A decorator delegates it (a decorator that inherited this default
     * would hide the tier of the provider it wraps).
     * </p>
     *
     * @param aTable
     *            the dataset whose variable is read — its own CDISC domain code and columns
     *            classify it, exactly as the scope matcher classifies it
     * @param aResolver
     *            resolves an {@code AP--} dataset's parent domain, whose class it inherits
     * @param aDomain
     *            the key the caller's domain tier already used (the dataset's CDISC domain, the
     *            {@code AP} prefix kept) — it decides the {@code --} substitution and the
     *            {@code AP--} shim, not the class
     * @param aVariable
     *            the variable name
     * @return the served attributes, or an empty map — the default — when this provider cannot
     *         answer, the run's IG defines the domain, no class places the dataset, or the model
     *         has no row for the variable
     */
    default Map<String, String> getIgAbsentVariableMetadata(IDataTable aTable,
            DatasetResolver aResolver, String aDomain, String aVariable)
    {
        return Map.of();
    }


    /**
     * Returns metadata for all variables defined in the Library for a domain. Each entry contains
     * keys: name, label, simpleDatatype, core, role, ordinal, codelist (codelist submission value
     * or null).
     *
     * @param domain
     *            the domain name
     * @return list of variable metadata maps, or empty list if domain unknown
     */
    List<Map<String, String>> getDomainVariables(String domain);


    /**
     * Returns metadata for all variables defined at the Model level for the observation class that
     * corresponds to the given IG domain. Entries use the same key set as
     * {@link #getDomainVariables(String)} (name, label, role, ordinal, ...). Variable names may
     * contain {@code "--"} wildcards that callers resolve to the current domain prefix.
     * <p>
     * Used by the {@code get_model_filtered_variables} operation (Fix #3), e.g. to obtain the set
     * of Model-level Timing variables the IG allows for a FINDINGS/INTERVENTIONS/EVENTS domain.
     * </p>
     *
     * @param domain
     *            the IG domain name (used to locate the observation class)
     * @return list of model-level variable metadata maps, or empty list if the class is unknown
     */
    default List<Map<String, String>> getModelVariables(String domain)
    {
        return List.of();
    }


    /**
     * Returns the list of published CDISC CT package identifiers available to the engine (e.g.
     * {@code "sdtmct-2023-10-26"}). Used by the {@code valid_codelist_dates} operation (Fix #4) to
     * derive the set of acceptable {@code TSVCDVER} values.
     *
     * @return list of CT package identifiers, or empty list if unavailable
     */
    default List<String> getPublishedCtPackages()
    {
        return List.of();
    }


    /**
     * Returns the set of values for a given CT attribute across every codelist (and term) in the
     * named CT package. Used by the {@code get_codelist_attributes} function (CDISC-CG0288,
     * {@link CodelistAttributes}), which resolves a CT package id per-row from data columns and
     * then extracts one of six attributes from the package:
     *
     * <ul>
     * <li>{@code "Codelist CCODE"} — every codelist's {@code conceptId}</li>
     * <li>{@code "Codelist Value"} — every codelist's {@code submissionValue}</li>
     * <li>{@code "Term CCODE"} — every term's {@code conceptId} (across all codelists)</li>
     * <li>{@code "Term Value"} / {@code "Term Submission Value"} — every term's
     * {@code submissionValue}</li>
     * <li>{@code "Term Preferred Term"} — every term's {@code preferredTerm}</li>
     * </ul>
     *
     * <p>
     * The returned list is order-preserving and de-duplicated. Implementations without CT-package
     * access (or for an unknown package / attribute) return an empty list, which the function
     * translates into the provider capability's "answered but unusable" signal
     * ({@code UnusableProviderAnswerException}) — the rule SKIPs.
     * </p>
     *
     * @param aCtPackageId
     *            the resolved CT package id (e.g. {@code "sdtmct-2024-09-27"})
     * @param aCtAttribute
     *            one of the six attribute names above
     * @return the attribute values (deduped, order-preserving), or empty list if unavailable
     */
    default List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
    {
        return List.of();
    }


    /**
     * Returns dataset-level metadata from the Library. Keys include: name, label, datasetStructure,
     * className.
     *
     * @param domain
     *            the domain name
     * @return metadata as key-value pairs, or empty map if unknown
     */
    Map<String, String> getDatasetMetadata(String domain);


    /**
     * Returns whether a codelist is extensible.
     *
     * <p>
     * F-corej-ct-02: an <em>unresolvable</em> codelist answers {@link Optional#empty()}, never a
     * defaulted boolean. Both extensibility accessors (this one and the
     * {@code var_codelist_extensible} attribute channel) share that miss behaviour, so "the
     * codelist could not be resolved" stays distinguishable from a real answer — a defaulted
     * {@code true} silently disarmed every shipped {@code == false} guard. Callers that need a
     * fail-open boolean (rule <em>generation</em>, the VLM Python-parity default) must spell the
     * default out via {@code orElse(...)} and own it.
     * </p>
     *
     * @param codelistName
     *            the codelist submission value (e.g., "NY", "SEX")
     * @return {@code true} if extensible, {@code false} if non-extensible (a codelist found with an
     *         unspecified flag counts as extensible); empty when the codelist cannot be resolved
     */
    Optional<Boolean> isCodelistExtensible(String codelistName);


    /**
     * G-516 ({@code PLAN-corej-engine-pack-l-gaps} P1, EP-D3, §10.1 M-b) — the extensibility of the
     * union of several codelists of the bound CT, named by submission value: the read behind
     * {@code codelist_terms(codelists=[…], level="codelist", returntype="extensible")}. The
     * semantics are those of {@code var_codelist_extensible} on a field bound to several codelists
     * (G-515 MC-D3): a member every submission value of which is a value of ONE earlier member is
     * that member's subset and takes no part; the union is extensible iff any other member is; a
     * member with an unpublished flag reads extensible. A repeated name is one member.
     *
     * <p>
     * Fail-closed: when <b>any</b> named codelist cannot be resolved — or none is named — the
     * answer is {@link Optional#empty()}, which the function turns into a visible SKIP (never the
     * flag of the members that do resolve).
     * </p>
     *
     * <p>
     * ⚠⚠ <b>No silent default.</b> The default throws: an inherited "cannot answer" would SKIP the
     * read silently on every run a decorator wraps (the Fix #368 shape), so a decorator must
     * forward this method and a leaf that serves codelists must implement it.
     * </p>
     *
     * @param codelistNames
     *            the codelist submission values, in member order
     * @return the union's flag, or empty when a named codelist cannot be resolved
     * @throws UnsupportedOperationException
     *             from a provider that does not serve the read
     */
    default Optional<Boolean> isCodelistListExtensible(List<String> codelistNames)
    {
        throw new UnsupportedOperationException(getClass().getName()
                + " does not serve isCodelistListExtensible (G-516): a decorator must forward it");
    }


    /**
     * E9 — the bound codelist's term submission value → term NCI concept-id (C-code) map for the
     * given variable in the given domain. Each entry maps a codelist term's {@code getCodeValue()}
     * (submission value, e.g. {@code "ALB"} / {@code "Albumin"}) to its {@code getConceptId()}
     * (e.g. {@code "C64431"}). Because paired {@code --TESTCD} / {@code --TEST} codelist terms
     * share their concept id in the CDISC CT, this map lets the
     * {@code library_variable_code_pair_matches} accessor compare a code value's concept id against
     * its paired decode value's concept id.
     *
     * <p>
     * The default is an empty map so datatable / Define providers need not implement it. The
     * Library provider ({@code MetadataLibraryProvider}) resolves the variable's bound codelist and
     * builds the map from its entries; an unbound variable or an unloaded codelist yields an empty
     * map. A variable whose metadata row binds several codelists maps the terms of every one the CT
     * carries, in the row's order, and a value two of them carry keeps the first one's concept id;
     * it is empty when the CT lacks the first codelist (G-515,
     * {@code PLAN-corej-engine-cdash-multi-codelist-fields} MC-D8).
     * </p>
     *
     * @param domain
     *            the domain name (e.g. {@code "LB"})
     * @param variable
     *            the variable name (e.g. {@code "LBTESTCD"} / {@code "LBTEST"})
     * @return submission value → concept id for the variable's bound codelist, or an empty map
     */
    default Map<String, String> getCodelistCodeMap(String domain, String variable)
    {
        return Map.of();
    }


    /**
     * Returns the standard name this provider is configured for.
     */
    @Nullable
    String getStandard();


    /**
     * The standard version this provider is configured for, or {@code null} when it states none.
     *
     * <p>
     * ⚑ Re-added by {@code PLAN-engine-tig-standard-runs} P2 (TX-D5, TX-D6) after its U5 retirement
     * (2026-09-25, "no production path asks a provider for its version"): a TIG provider carries
     * its leg in its version ({@code <v>/<leg>}, e.g. {@code 1-0/send}), and the family readers
     * below the run's kind — {@code valid_codelist_dates()} without types,
     * {@code get_codelist_attributes}'s Trial Summary package, the dataset-class ladder — read the
     * leg from here through {@link TigLegs#familyOf}. A <b>decorator must forward it</b>:
     * inheriting this {@code null} would make a wrapped TIG provider read as no family at all, and
     * its family-keyed answers would silently go empty.
     * </p>
     *
     * @return the configured version, or {@code null}
     */
    default @Nullable String getVersion()
    {
        return null;
    }


    /**
     * Returns the Define-XML version of the loaded study library, if any (e.g. {@code "2.0.0"}).
     * Implementations that source metadata from a Define-XML file return its
     * {@code def:DefineVersion} attribute; implementations that read metadata from elsewhere (raw
     * study libraries, CDISC Library API only) return {@code null}.
     *
     * <p>
     * Used by {@code JsonReportWriter} to populate {@code Conformance_Details.Define_XML_Version};
     * a {@code null} return causes the field to be omitted from the report.
     * </p>
     *
     * @return the Define-XML version string, or {@code null} when the library was not built from a
     *         Define-XML
     */
    default @Nullable String getDefineVersion()
    {
        return null;
    }


    /**
     * {@code PLAN-engine-gap-define-version-accessor} (EG-3): the {@code def:DefineVersion} of the
     * Define-XML the run is bound to, verbatim ({@code "2.0.0"}, {@code "2.1.0"}), or {@code null}
     * when none is known. Backs {@code define_version()}. Unlike {@link #getDefineVersion()} —
     * whose meaning {@code LibraryAnswerability} rests on (<em>"this provider's fallback is a
     * Define-XML library"</em>, Fix #369) — this answers the bound define's own statement: the
     * Define provider reads its parsed ODM first, so the answer is there also where no
     * datatable-backed define stands behind it (every {@code .cdt} scenario, EGV-D2). The default
     * is {@link #getDefineVersion()}, which is the same attribute where a provider holds the define
     * only as a library ({@code MetadataLibraryProvider}). A <b>decorator must forward it</b>:
     * inheriting the default would answer its own {@code getDefineVersion()} and skip the base's
     * ODM.
     *
     * @return the bound Define-XML's version, or {@code null}
     */
    default @Nullable String getBoundDefineVersion()
    {
        return getDefineVersion();
    }


    /**
     * Returns the ordered Model-level variable names that the standard exposes for the dataset's
     * observation class, including the IG-side overrides that {@code Python}'s
     * {@code get_variables_metadata_from_standard_model} produces. This is the load-bearing
     * accessor for Fix #42 Phase 2.
     *
     * <p>
     * Implementations with direct CDISC Library product access (see
     * {@code MetadataLibraryProvider}'s product-aware constructors) walk the typed
     * {@code SdtmClass.classVariables()} / ADaM {@code AdamVariableSet.analysisVariables()}
     * hierarchy. Implementations without product access return {@code null} as the "library not
     * available" signal — callers (e.g. {@code RuleRunner}) translate that into a SKIPPED rule
     * outcome, identically to every other Library-backed function's unusable answer
     * ({@code UnusableProviderAnswerException}).
     * </p>
     *
     * @param aTable
     *            the dataset whose model-level variables are requested. The dataset's domain name
     *            (and class, if known) is used to locate the owning observation class.
     * @param aResolver
     *            cross-domain resolver; may be needed when the model walk consults sibling datasets
     *            (e.g. SUPP/AP/SQ shimming). Implementations that don't need the resolver may
     *            ignore the argument.
     * @return ordered list of Model-level variable names; an empty list when no observation class
     *         places the dataset, or when the linked model carries no variables for the class it is
     *         placed in (e.g. {@code SM}, {@code TD}, {@code TM} under SDTMIG 3.1.2) — a domain the
     *         run's IG does not define is classified exactly as the scope matcher classifies it
     *         ({@code ScopeClassLadder.classOf}, {@code PLAN-custom-domain-model-walk}); or
     *         {@code null} if the implementation has no product access and therefore cannot answer.
     */
    default @Nullable List<String> getStandardModelVariables(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return null;
    }


    /**
     * Detailed companion to {@link #getStandardModelVariables} — returns the same resolved
     * variables, but each entry carries the variable's full attribute map (Python
     * {@code variables_metadata} shape). The {@code get_dataset_filtered_variables} and
     * {@code get_model_filtered_variables} Operations consume this output so they can filter by
     * attribute (e.g. {@code role = "Timing"}) before projecting to names.
     *
     * <p>
     * ⭐ <b>The row keys are
     * {@link net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes#KEYS}</b> —
     * {@code name}, {@code role}, {@code core}, {@code simpleDatatype}, {@code label},
     * {@code ordinal}, {@code description}, {@code roleDescription}, {@code definition},
     * {@code notes}, {@code examples}, {@code usageRestrictions}, {@code variableCcode},
     * {@code describedValueDomain} — and an entry carries only the ones its source product
     * populated, so the key set varies per dataset and per level. ⚠ This javadoc enumerated six
     * until 2026-09-08; a {@code key_name} filter naming any of the other eight matched nothing,
     * silently. Read that class before trusting any list of these keys, here or in a plan.
     * </p>
     *
     * <p>
     * ⛔ The three list-valued stored fields ({@code valueList}, {@code codelistSubmissionValues},
     * {@code codelistIds}) are deliberately absent: the row is {@code Map<String, String>}, so
     * there is no honest scalar for them, and a {@code key_name} naming one is a load error.
     * </p>
     *
     * <p>
     * Implementations without product access return {@code null} as the "library not available"
     * signal — same semantics as the names-only counterpart.
     * </p>
     *
     * @param aTable
     *            the dataset whose model-level variables are requested.
     * @param aResolver
     *            cross-domain resolver; may be needed when the model walk consults sibling
     *            datasets. Implementations that don't need it may ignore the argument.
     * @return ordered list of attribute maps (one per resolved variable, with the substituted name
     *         under the {@code name} key), an empty list if the class is unknown, or {@code null}
     *         if the implementation has no product access.
     */
    default @Nullable List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return null;
    }


    /**
     * EC-85 — the algorithm-A model walk for an <b>explicitly named</b> observation class, using
     * this dataset's domain only for the {@code --} substitution and the SUPP/AP shims. Returns the
     * same attribute-map shape as {@link #getStandardModelVariablesDetailed}. {@code null} means
     * library-not-available (no product access, an ADaM-only provider, or a class this model does
     * not carry) — the {@code get_model_filtered_variables} caller SKIPs the rule rather than
     * testing membership against nothing. Deliberately a separate method rather than a 3-arg
     * overload of the 2-arg accessor: an overload with a delegating default would orphan the
     * existing overrides in the delegating providers, which would keep compiling and stop being
     * called.
     *
     * @param aTable
     *            the dataset whose domain prefix substitutes {@code --}.
     * @param aResolver
     *            cross-domain resolver; implementations that don't need it may ignore it.
     * @param aModelClass
     *            the class name, already validated at rule load against
     *            {@link net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses#MODEL_CLASS_NAMES}.
     * @return ordered attribute maps (substituted name under {@code name}), or {@code null} when
     *         the class cannot be served.
     */
    default @Nullable List<Map<String, String>> getStandardModelVariablesForClass(IDataTable aTable,
            DatasetResolver aResolver, String aModelClass)
    {
        return null;
    }


    /**
     * EC-85 — the class-keyed counterpart of {@link #getModelVariables(String)}: the legacy /
     * harness fallback {@code get_model_filtered_variables} takes when
     * {@link #getStandardModelVariablesForClass} returns {@code null}. Names are served
     * <em>unsubstituted</em> ({@code --TERM}); the operation substitutes the dataset's prefix.
     *
     * @param aModelClass
     *            the normalised class name (e.g. {@code "EVENTS"})
     * @return the class's model-variable metadata maps, or an empty list when unknown
     */
    default List<Map<String, String>> getModelVariablesForClass(String aModelClass)
    {
        return List.of();
    }


    /**
     * Detailed algorithm-B companion (IG-base + Model-merge) used by
     * {@code get_dataset_filtered_variables}. Mirrors Python's
     * {@code get_variables_metadata_from_standard}: the model-side class walk is overwritten by the
     * IG dataset variables (detectable classes) or replaced by the pure IG dataset variables
     * (non-detectable, non-custom). A custom domain — one the run's IG does not define, classified
     * as the scope matcher classifies it ({@code PLAN-custom-domain-model-walk}) — emits the model
     * walk of its class when that class is a general-observation one; placed in a special-purpose,
     * trial-design or relationship class it answers only what that class's own class variables and,
     * for an {@code AP--} dataset, the associated-persons identifiers contribute — in the stored
     * SDTM models none for those classes, so the empty list for any other dataset — because this
     * algorithm has no domain-keyed model tier (algorithm A,
     * {@link #getStandardModelVariablesDetailed}, serves the linked model's own dataset table for
     * it). Each entry carries the variable's full attribute map (Python {@code variables_metadata}
     * shape) — the same key vocabulary as {@link #getStandardModelVariablesDetailed}, namely
     * {@link net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes#KEYS}. ⚠ It is the
     * <b>same</b> vocabulary and not an IG-only subset: this walk's identifier / class / timing
     * buckets come from the <em>Model</em> product, so a model-only field such as {@code notes}
     * reaches this output too (and a custom domain skips the IG merge entirely).
     *
     * <p>
     * Contrast with {@link #getStandardModelVariablesDetailed}, which is the algorithm-A pure-Model
     * walk (no IG overwrite) consumed by {@code get_model_filtered_variables}.
     * </p>
     *
     * <p>
     * Implementations without product access return {@code null} as the "library not available"
     * signal — same semantics as the other detailed accessors.
     * </p>
     *
     * @param aTable
     *            the dataset whose IG-base + Model-merge variables are requested.
     * @param aResolver
     *            cross-domain resolver; may be needed when the walk consults sibling datasets.
     * @return ordered list of attribute maps (one per resolved variable, with the substituted name
     *         under the {@code name} key), an empty list if the class is unknown, or {@code null}
     *         if the implementation has no product access.
     */
    default @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return null;
    }


    /**
     * Returns the observation class name that owns the given dataset (e.g. {@code "Findings"},
     * {@code "Events"}, {@code "BASIC DATA STRUCTURE"}). Used by the Fix #41 custom-domain check
     * and Fix #42 Phase 2's class-hierarchy walk.
     *
     * <p>
     * Implementations with direct CDISC Library product access (see
     * {@code MetadataLibraryProvider}'s product-aware constructors) follow the documented
     * precedence: Define-XML class first, then product reverse-walk, then a custom-domain sniffer.
     * Implementations without product access return {@code null} — the rule path that consults this
     * method falls back to the per-table {@code IMetadataLibrary} class name.
     * </p>
     *
     * @param aDomain
     *            the dataset / domain name (e.g. {@code "AE"}, {@code "MYBP"})
     * @return the class name, or {@code null} when the implementation cannot resolve it
     */
    default @Nullable String getDatasetClass(String aDomain)
    {
        return null;
    }


    /**
     * Two-argument variant for split datasets (Fix #60). The IMetadataLibrary view is keyed by
     * <em>member name</em> (e.g. {@code LBHE}, {@code LBCH}); the CDISC products and the
     * custom-domain sniffer key off the <em>CDISC domain code</em> (e.g. {@code LB}). Callers that
     * have both — typically via
     * {@link net.cumba.corej.core.metadata.CdiscDomainResolver#cdiscDomainOf} — should prefer this
     * overload so the three resolution tiers each see the right key.
     *
     * <p>
     * The default implementation delegates to the single-arg form with {@code aCdiscDomain},
     * preserving pre-Fix-#60 behaviour for providers that do not override it.
     * </p>
     *
     * @param aMemberName
     *            the library member / file name as loaded (used for tier 1 IMetadataLibrary
     *            lookups)
     * @param aCdiscDomain
     *            the CDISC domain code (used for tier 2 product reverse-walk and the tier 3
     *            custom-domain sniffer's {@code --}-prefixed topic checks)
     * @return the class name, or {@code null} when no tier resolves it
     */
    default @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain)
    {
        return getDatasetClass(aCdiscDomain);
    }


    /**
     * Three-argument variant: {@code aActualColumns} are the column names of the dataset under
     * validation. The tier-3 custom-domain sniffer uses them to classify datasets the metadata
     * library does not carry (e.g. {@code SUPP--}), mirroring Python's
     * {@code handle_custom_domains} run against the actual dataset rather than a metadata-library
     * table.
     *
     * <p>
     * The default implementation ignores the columns and delegates to the two-arg form, preserving
     * behaviour for providers that do not override it.
     * </p>
     *
     * @param aMemberName
     *            the library member / file name as loaded (tier 1 IMetadataLibrary lookups)
     * @param aCdiscDomain
     *            the CDISC domain code (tier 2 product reverse-walk and the tier 3 sniffer)
     * @param aActualColumns
     *            column names of the dataset under validation; may be {@code null}/empty
     * @return the class name, or {@code null} when no tier resolves it
     */
    default @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain,
            @Nullable Set<String> aActualColumns)
    {
        return getDatasetClass(aMemberName, aCdiscDomain);
    }

}
