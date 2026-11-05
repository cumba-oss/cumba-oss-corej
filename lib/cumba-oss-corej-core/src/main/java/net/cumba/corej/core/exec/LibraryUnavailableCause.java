package net.cumba.corej.core.exec;

import org.jspecify.annotations.Nullable;

/**
 * Why a provider's library is unavailable ({@link MetadataProvider#isLibraryUnavailable()}), as a
 * clause the skip reasons and the report's {@code Library_Metadata_Basis} line quote — e.g.
 * <em>"standard cdashig 2-3 is not served by the metadata store"</em>
 * ({@code PLAN-corej-engine-cdash-metadata} CE-D1: a run whose standard the store never serves says
 * so, instead of claiming the CDISC Library <em>"could not be consulted"</em>).
 *
 * <p>
 * Read through {@link LibraryAnswerability#unavailableCause}, which answers the generic
 * {@link LibraryAnswerability#LIBRARY_NOT_CONSULTED} clause for a provider that does not implement
 * this or names no cause. ⚑ Deliberately <b>not</b> a {@link MetadataProvider} {@code default}: the
 * cause is wording, never a capability — a wrapper that does not forward it still SKIPs (the SKIP
 * is {@code isLibraryUnavailable()}'s, which every decorator must delegate), it only says the
 * generic clause. The run's two decorators ({@code CompanionDomainsProvider},
 * {@code DefineXmlMetadataProvider}) forward it.
 * </p>
 */
public interface LibraryUnavailableCause
{

    /**
     * The cause clause of this provider's unavailable library.
     *
     * @return the clause (lower-case start, no final stop), or {@code null} when the library is
     *         available or its cause is the generic one
     */
    @Nullable
    String libraryUnavailableCause();

}
