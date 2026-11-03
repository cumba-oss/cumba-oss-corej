package net.cumba.corej.core.metadata;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataProductCatalogue;
import net.cumba.cdisc.metadata.store.MetadataStoreLocation;
import net.cumba.cdisc.metadata.store.standards.ProductKeyResolver;
import org.jspecify.annotations.Nullable;

/**
 * The product catalogue of the store the engine run is configured to read: the run's location rule
 * ({@link MetadataStoreLocation#resolveConfiguredFile(String)}: explicit, then
 * {@code CDISC_METADATA_STORE}, then {@code cdisc.metadata.store}) over
 * {@link MetadataProductCatalogue#open(Path)}. The catalogue itself lives with the store in
 * {@code cumba-cdisc-metadata-store}; only this resolution step is the engine's
 * (PLAN-metadata-store-split D4). Deliberately unmemoised, like the catalogue: a re-seeded store is
 * picked up on the next call.
 */
public final class ConfiguredProductCatalogue
{

    private ConfiguredProductCatalogue()
    {
    }


    /**
     * The catalogue of the ambiently configured store, i.e. {@link #configuredFrom(String)
     * configuredFrom(null)}.
     *
     * @return the configured catalogue (possibly empty)
     */
    public static MetadataProductCatalogue configured()
    {
        return configuredFrom(null);
    }


    /**
     * The catalogue for the current configuration, with an explicit store file taking precedence
     * over the ambient one: a surface that lets the user <em>name</em> a store must not have that
     * choice outranked by an ambient {@code CDISC_METADATA_STORE} (F2). Empty when nothing resolves
     * or the store cannot be read.
     *
     * @param aExplicitStore
     *            the caller's explicitly named store file (a dialog field, a CLI flag);
     *            {@code null}/blank resolves the ambient configuration
     * @return the configured catalogue (possibly empty)
     */
    public static MetadataProductCatalogue configuredFrom(@Nullable String aExplicitStore)
    {
        Path store = MetadataStoreLocation.resolveConfiguredFile(aExplicitStore);
        return store == null ? MetadataProductCatalogue.of(Set.of())
                : MetadataProductCatalogue.open(store);
    }


    /**
     * Convenience over {@link ProductKeyResolver#resolveAll(List, MetadataProductCatalogue)} that
     * builds the catalogue from the current configuration: since cache P4 that is the unified
     * metadata store ({@code CDISC_METADATA_STORE} / {@code cdisc.metadata.store}) and nothing
     * else. With no store available only full-form tokens resolve — see {@link ProductKeyResolver}.
     *
     * <p>
     * ⚑ It took two further parameters until 2026-09-26, a pre-P4 pickle-cache and API-cache
     * override that the body ignored and every caller passed as {@code null}; removed as dead API
     * by PLAN-dead-code-followups F-2.
     * </p>
     *
     * @param tokens
     *            the user tokens, in precedence order
     * @return the resolved cache keys, in order
     * @throws IllegalArgumentException
     *             when any token fails to resolve; the message lists every failure
     */
    public static List<String> resolveAllConfigured(List<String> tokens)
    {
        return resolveAllConfigured(tokens, null);
    }


    /**
     * As {@link #resolveAllConfigured(List)}, against the catalogue of the store the RUN resolves
     * (review round 2, M-MP): {@code aExplicitStore} is the run's own store parameter (the CLI's
     * {@code -ca}, the data browser's field, the REST deployment's target store) and outranks the
     * ambient {@code CDISC_METADATA_STORE} / {@code cdisc.metadata.store} exactly as it does for
     * the run itself — so a token is never validated against a store the run will not read.
     *
     * @param tokens
     *            the user tokens, in precedence order
     * @param aExplicitStore
     *            the run's explicit store, or {@code null} for the ambient configuration alone
     * @return the resolved cache keys, in order
     * @throws IllegalArgumentException
     *             when any token fails to resolve; the message lists every failure
     */
    public static List<String> resolveAllConfigured(List<String> tokens,
            @Nullable String aExplicitStore)
    {
        if (tokens.isEmpty())
        {
            return List.of();
        }
        return ProductKeyResolver.resolveAll(tokens, configuredFrom(aExplicitStore));
    }

}
