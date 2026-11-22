package net.cumba.corej.core.gen;

import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.metadata.store.CtStandardRef;
import net.cumba.corej.core.exec.DefineStandardReference;
import org.jspecify.annotations.Nullable;

/**
 * Provides access to Define-XML metadata for a submission. Optional — when not configured,
 * Define-XML rules are silently skipped.
 * <p>
 * Supports both Define-XML v2.0 and v2.1. Version differences are handled by the implementation.
 * This is a plain interface — no service file resolution. Implementations are created by the caller
 * (e.g., an adapter mapping from {@code net.cumba.cdisc.define} structures).
 * </p>
 */
public interface DefineXMLProvider
{

    /**
     * Returns dataset-level metadata from Define-XML.
     * <p>
     * Expected keys: {@code name}, {@code label}, {@code structure}, {@code class},
     * {@code purpose}, {@code repeating}, {@code isReferenceData}, {@code comment}.
     * </p>
     *
     * @param datasetName
     *            the dataset name (e.g., "DM", "ADSL")
     * @return metadata as key-value pairs, or empty map if not defined
     */
    Map<String, String> getDatasetMetadata(String datasetName);


    /**
     * Fix #119: the dataset's declared {@code def:Class} value (2.1 element form preferred over the
     * 2.0 attribute), verbatim — the "declared" channel of the {@code Scope.Data_Structures}
     * determination under {@code corej.defineFirst}.
     *
     * @param datasetName
     *            the dataset name
     * @return the declared class, or {@code null} when the define declares none
     */
    default @Nullable String getDeclaredClass(String datasetName)
    {
        return null;
    }


    /**
     * Fix #119: the dataset's declared Define-XML 2.1 {@code <def:SubClass>} names, in declaration
     * order; empty when none are declared.
     *
     * @param datasetName
     *            the dataset name
     * @return the declared subclass names
     */
    default List<String> getDeclaredSubClasses(String datasetName)
    {
        return List.of();
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} P4 (EG-FSC-01, EP-D5): what the define states about the
     * dataset's standard — its Define-XML 2.1 {@code ItemGroupDef} {@code def:IsNonStandard} /
     * {@code def:StandardOID}, or {@link DefineStandardReference#NO_STANDARDS} for a define without
     * {@code def:Standards} (the Define-XML 2.0 shape). Backs {@code ds_is_nonstandard("DEFINE")}.
     * The default reads nothing ({@link DefineStandardReference#NOT_SERVED}), which SKIPs the rule.
     *
     * @param datasetName
     *            the dataset name
     * @return the define's statement
     */
    default DefineStandardReference getStandardReference(String datasetName)
    {
        return DefineStandardReference.NOT_SERVED;
    }


    /**
     * Returns variable definitions for a dataset from Define-XML.
     * <p>
     * Each entry contains keys: {@code name}, {@code label}, {@code dataType}, {@code length},
     * {@code significantDigits}, {@code origin}, {@code originType}, {@code role}, {@code codelist}
     * (OID), {@code codelistName}, {@code mandatory}, {@code orderNumber}, {@code ccode} (the
     * variable's codelist NCI {@code ExtCodeID}, or empty when none), and
     * {@code codelist_coded_codes} (a JSON array string of the codelist's coded codes, or
     * {@code "[]"} when none). The last two mirror the Python reference engine's
     * {@code define_variable_ccode} / {@code define_variable_codelist_coded_codes} and back
     * CDISC-CG0001. EC-19 adds {@code has_codelist} ({@code "true"}/{@code "false"} — whether the
     * {@code ItemDef} binds a {@code CodeListRef}) and {@code codelist_coded_values} (a JSON array
     * string of the codelist's enumerated submission values, or {@code "[]"} when none), mirroring
     * the Python {@code define_variable_has_codelist} /
     * {@code define_variable_codelist_coded_values} columns and backing the
     * {@code Value Check against Define XML Variable} rule type (SD0037).
     * </p>
     *
     * @param datasetName
     *            the dataset name
     * @return list of variable metadata maps, or empty list if not defined
     */
    List<Map<String, String>> getVariables(String datasetName);


    /**
     * Returns codelist terms defined in Define-XML.
     * <p>
     * Each entry contains keys: {@code codedValue}, {@code decode}, {@code extensible}
     * (true/false).
     * </p>
     *
     * @param codelistOID
     *            the codelist OID from Define-XML
     * @return list of term entries, or empty list
     */
    List<Map<String, String>> getCodelistTerms(String codelistOID);


    /**
     * Returns the list of all dataset names defined in Define-XML.
     */
    List<String> getDatasetNames();


    /**
     * {@code PLAN-engine-gap-define-has-no-data} (EG-2, board G-612): the names of the dataset
     * definitions the Define-XML marks as planned but without data — the {@code ItemGroupDef}s
     * carrying {@code def:HasNoData="Yes"} (Define-XML 2.1 §5.3.11), in declaration order. Exactly
     * the value {@code "Yes"} marks a definition (any other value, or none, marks nothing — a wrong
     * value is define conformance's finding); a nameless or blank-named definition is skipped, as
     * {@link #getDatasetNames()} skips it. Version-independent. The default marks nothing; only the
     * ODM reader overrides it.
     *
     * @return the marked dataset names, never {@code null}
     */
    default List<String> getNoDataDatasetNames()
    {
        return List.of();
    }


    /**
     * Returns the key variables for a dataset as defined in Define-XML.
     *
     * @param datasetName
     *            the dataset name
     * @return list of key variable names, or empty list
     */
    List<String> getKeyVariables(String datasetName);


    /**
     * {@code PLAN-corej-engine-gaps-send} G-204: whether the Define-XML declares the dataset at all
     * — resolved as {@link #getKeyVariables} resolves it (an {@code ItemGroupDef} whose
     * {@code Name} <em>or</em> {@code Domain} is {@code datasetName}, so a split {@code LBCH} with
     * {@code Domain="LB"} counts for {@code LB}). Tells "declared, with no key variables" (a real,
     * empty answer) from "not in this Define" (nothing to answer). The default reads
     * {@link #getDatasetMetadata}: a declared dataset has at least its name there.
     *
     * @param datasetName
     *            the dataset name
     * @return {@code true} when the Define-XML declares the dataset
     */
    default boolean declaresDataset(String datasetName)
    {
        return !getDatasetMetadata(datasetName).isEmpty();
    }


    /**
     * {@code PLAN-bugfix-engine-leftovers} EB2 (ruling EB-Q2 (c)): the {@code Domain} attribute of
     * the {@code ItemGroupDef} whose {@code Name} is {@code datasetName} (compared ignoring case),
     * or {@code null} when no such group exists or it carries no {@code Domain}. For a split
     * dataset it is the parent domain ({@code QSCG} / {@code QSMM} → {@code QS}); for a
     * supplemental qualifiers dataset, by the Define-XML 2.1 business rule, it is the parent too
     * ({@code SUPPAE} → {@code AE}) — which is why the dataset-domain reader that consults it
     * ({@code CdiscDomainResolver}) never applies it to a supplemental or relationship dataset.
     * Unlike {@link #getKeyVariables} it matches the {@code Name} only: the member IS the dataset.
     *
     * @param datasetName
     *            the dataset (member) name, e.g. {@code FACE}
     * @return the declared domain, or {@code null}
     */
    default @Nullable String getDeclaredDomain(String datasetName)
    {
        return null;
    }


    /**
     * The active {@code MetaDataVersion} of the parsed Define-XML, or {@code null} when this
     * provider is not backed by a parsed ODM model (a datatable- or stub-backed provider).
     * <p>
     * Used to build the per-record value-level metadata resolver
     * ({@code net.cumba.corej.core.metadata.VlmResolver}), which reads the
     * {@code ValueListDef}/{@code WhereClauseDef} structures the flat accessors above do not
     * expose.
     * </p>
     *
     * @return the parsed {@code MetaDataVersion}, or {@code null}
     */
    default @Nullable MetaDataVersion metaDataVersion()
    {
        return null;
    }


    /**
     * {@code PLAN-dictionary-seeder} Phase 6b (D6) — the external-dictionary versions this
     * Define-XML declares via {@code CodeList/ExternalCodeList}, as a version-<em>selection</em>
     * source for the installed dictionary store. Never a version check: no conformance finding
     * compares a declared version against a loaded one.
     *
     * <p>
     * Keys are house dictionary types ({@code meddra}, {@code whodrug}, {@code loinc},
     * {@code medrt}, {@code unii}, {@code snomed}, {@code neoplasm}); the {@code Dictionary}
     * attribute is matched case-insensitively, ignoring non-alphanumeric characters (so
     * {@code MedDRA}, {@code MED-RT} and {@code WHO Drug} all resolve). A dictionary the store does
     * not model, or an {@code ExternalCodeList} without both attributes, contributes nothing.
     * </p>
     *
     * @return declared type &rarr; version, empty when this provider is not ODM-backed or the
     *         define declares none
     */
    default Map<String, String> externalDictionaryVersions()
    {
        return Map.of();
    }


    /**
     * PLAN-define-driven-ct-selection.md §4.1 — the controlled-terminology packages this document
     * declares conformance to via {@code def:Standards} ({@code Type="CT"} entries only), in
     * document order.
     *
     * <p>
     * Empty for a Define-XML 2.0 document (the {@code def:Standards} element does not exist before
     * 2.1 — the run then falls back to the user's CT selection, §4.2), for a provider not backed by
     * a parsed ODM model, and for a 2.1 document that declares no CT standard. A {@code Type="IG"}
     * entry never contributes — driving metadata-product selection from the IG declaration is
     * explicitly out of scope (plan §6).
     * </p>
     *
     * @return the declared CT package references, empty when the document declares none
     */
    default List<CtStandardRef> declaredCtPackages()
    {
        return List.of();
    }

}
