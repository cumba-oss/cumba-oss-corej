package net.cumba.corej.core.metadata;

/**
 * The meta-key contract between {@link net.cumba.datatable.metadata.IMetadataLibrary} producers and
 * {@link MetadataLibraryProvider} — aliases of {@link net.cumba.datatable.study.MetadataKeys},
 * which moved with its producer over the metadata store ({@code CdiscLibraryMetadataLibrary}) to
 * {@code cumba-datatable-study} (PLAN-metadata-store-split MS-Q9 (7)). Each alias is the study
 * constant itself (a compile-time constant), so a producer and the engine cannot disagree on a
 * key's spelling; the engine's readers keep their import.
 */
public final class MetadataKeys
{

    /** {@link net.cumba.datatable.study.MetadataKeys#STANDARD_NAME}. */
    public static final String STANDARD_NAME = net.cumba.datatable.study.MetadataKeys.STANDARD_NAME;

    /** {@link net.cumba.datatable.study.MetadataKeys#STANDARD_VERSION}. */
    public static final String STANDARD_VERSION = net.cumba.datatable.study.MetadataKeys.STANDARD_VERSION;

    /** {@link net.cumba.datatable.study.MetadataKeys#CT_VERSION}. */
    public static final String CT_VERSION = net.cumba.datatable.study.MetadataKeys.CT_VERSION;

    /** {@link net.cumba.datatable.study.MetadataKeys#IS_CUSTOM_DOMAIN}. */
    public static final String IS_CUSTOM_DOMAIN = net.cumba.datatable.study.MetadataKeys.IS_CUSTOM_DOMAIN;

    /** {@link net.cumba.datatable.study.MetadataKeys#MODEL_VARIABLES}. */
    public static final String MODEL_VARIABLES = net.cumba.datatable.study.MetadataKeys.MODEL_VARIABLES;

    /** {@link net.cumba.datatable.study.MetadataKeys#PUBLISHED_CT_PACKAGES}. */
    public static final String PUBLISHED_CT_PACKAGES = net.cumba.datatable.study.MetadataKeys.PUBLISHED_CT_PACKAGES;

    /** {@link net.cumba.datatable.study.MetadataKeys#CLASS_NAME}. */
    public static final String CLASS_NAME = net.cumba.datatable.study.MetadataKeys.CLASS_NAME;

    /** {@link net.cumba.datatable.study.MetadataKeys#DATASET_STRUCTURE}. */
    public static final String DATASET_STRUCTURE = net.cumba.datatable.study.MetadataKeys.DATASET_STRUCTURE;

    /** {@link net.cumba.datatable.study.MetadataKeys#CORE}. */
    public static final String CORE = net.cumba.datatable.study.MetadataKeys.CORE;

    /** {@link net.cumba.datatable.study.MetadataKeys#ROLE}. */
    public static final String ROLE = net.cumba.datatable.study.MetadataKeys.ROLE;

    /** {@link net.cumba.datatable.study.MetadataKeys#CODELIST}. */
    public static final String CODELIST = net.cumba.datatable.study.MetadataKeys.CODELIST;

    /**
     * {@link net.cumba.datatable.study.MetadataKeys#CODELISTS} — a <b>column</b> meta value whose
     * type is {@code List<String>}, not {@code String}: every codelist the column's metadata row
     * binds, in the row's order, served only for two or more, its head equal to
     * {@code getCodelist()}. A consumer reads it with {@code getMetaValue}, never through a string
     * accessor, and falls back to {@code [getCodelist()]} where it is absent (a one-codelist
     * column, every other producer). {@link MetadataLibraryProvider} is its one consumer: it takes
     * the list only when its head equals the column's codelist, answers the codelist keys from the
     * members the run's CT carries, and reports {@code codelist} / {@code ccode} as the first
     * (engine gap G-515, {@code PLAN-corej-engine-cdash-multi-codelist-fields} MC-D5, MC-D7; code
     * review L3).
     */
    public static final String CODELISTS = net.cumba.datatable.study.MetadataKeys.CODELISTS;

    /** {@link net.cumba.datatable.study.MetadataKeys#CODELIST_CONCEPT_ID}. */
    public static final String CODELIST_CONCEPT_ID = net.cumba.datatable.study.MetadataKeys.CODELIST_CONCEPT_ID;

    /** {@link net.cumba.datatable.study.MetadataKeys#CODELIST_SUBMISSION_VALUE}. */
    public static final String CODELIST_SUBMISSION_VALUE = net.cumba.datatable.study.MetadataKeys.CODELIST_SUBMISSION_VALUE;

    /** {@link net.cumba.datatable.study.MetadataKeys#CODELIST_PREFERRED_TERM}. */
    public static final String CODELIST_PREFERRED_TERM = net.cumba.datatable.study.MetadataKeys.CODELIST_PREFERRED_TERM;

    /** {@link net.cumba.datatable.study.MetadataKeys#CODELIST_SYNONYMS}. */
    public static final String CODELIST_SYNONYMS = net.cumba.datatable.study.MetadataKeys.CODELIST_SYNONYMS;

    /** {@link net.cumba.datatable.study.MetadataKeys#TERM_SYNONYMS}. */
    public static final String TERM_SYNONYMS = net.cumba.datatable.study.MetadataKeys.TERM_SYNONYMS;

    private MetadataKeys()
    {
        // constants holder
    }
}
