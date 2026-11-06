package net.cumba.corej.core.exec;

/**
 * The library reads a provider may refuse <b>per call</b>, while it stays answerable for every
 * other read ({@code PLAN-corej-engine-cdash-metadata} C-8b): the argument of
 * {@link MetadataProvider#libraryReadRefusal}. Before C-8b a SKIP was provider-global
 * ({@link MetadataProvider#isLibraryUnavailable()}); a CDASH run's library answers its field order
 * and codelists but has no answer for the SDTM core obligations, the SDTM model, or the field list
 * of a domain whose fields exist only in scenarios — each of which must SKIP with its own reason,
 * never answer {@code []}.
 */
public enum LibraryRead
{

    /**
     * {@code required_variables()} / {@code expected_variables()}: the IG's {@code Req} /
     * {@code Req}+{@code Exp} lists. CDASHIG states no such core (its cores are {@code HR},
     * {@code R/C}, {@code O}; catalog {@code Q361}), so a CDASH provider refuses it (CE-Q1).
     */
    CORE_OBLIGATIONS,

    /**
     * A domain's IG field list: {@code get_column_order_from_library()} with or without
     * {@code core=}. A CDASH provider refuses it for a domain the IG publishes no domain-level
     * field table for (a scenario-only domain, until a scenario is placed) and for a domain the IG
     * does not define (a CDASH run reads no model to walk).
     */
    DOMAIN_FIELDS,

    /**
     * The SDTM model walks ({@code get_model_column_order()}, {@code get_model_filtered_variables},
     * {@code get_permitted_column_order()}, {@code get_parent_model_column_order},
     * {@code model_qualifier_label}, {@code model_qualifier_name}). A CDASH provider binds no SDTM
     * model (CE-D3) and refuses them.
     */
    MODEL
}
