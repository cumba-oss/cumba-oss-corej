package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.List;

import lombok.Builder;
import lombok.Singular;
import lombok.Value;

import org.jspecify.annotations.Nullable;

/**
 * Declarative reference to a <em>real</em> CDISC Library, parsed from a {@code #library-ref}
 * directive. Carries only the selection inputs that actually reach the library metadata — the store
 * location is intentionally absent and comes from the environment ({@code CDISC_METADATA_STORE} /
 * {@code cdisc.metadata.store}; cache plan P4 replaced the live CDISC Library API with the unified
 * metadata store).
 *
 * <p>
 * This object performs no I/O; {@link ScenarioLibraryResolver} turns it into a
 * {@link net.cumba.corej.core.exec.MetadataProvider} (or signals that the Library is unavailable).
 * </p>
 *
 * <p>
 * Only {@code standard}, {@code version} and {@code ctPackages} are passed to the store-backed
 * provider factory. {@code useCase} and {@code defineVersion} are deliberately not modelled:
 * neither reaches the library metadata ({@code useCase} filters rules — a rule whose
 * {@code Scope.Use_Case} names only other use cases is reported SKIPPED, which a {@code .cdt}
 * scenario cannot request; {@code defineVersion} only labels the report).
 * </p>
 */
@Value
@Builder(toBuilder = true)
public class LibraryRef
{

    /** Standard identifier, e.g. {@code "sdtmig"}, {@code "adamig"}. Required. */
    String standard;

    /** Standard version, e.g. {@code "3-4"}, {@code "1-3"}. Required. */
    String version;

    /** Candidate CT-package ids, e.g. {@code "sdtmct-2024-09-27"}. May be empty. */
    @Singular
    List<String> ctPackages;

    /**
     * Optional substandard selector ({@code sdtm|send|adam|cdash}). Retained for forward-compat
     * only — the store-backed resolver ignores it and, because the scenario picks its rule by
     * {@code coreId}, it currently has no effect.
     */
    @Nullable
    String substandard;

    /**
     * {@code companion=none} — the opt-out of the companion SDTM product the host's packaging
     * declares for an ADaM ref ({@code PLAN-corej-engine-followups-0e} D11: a {@code #library-ref}
     * scenario runs as its package does in production, with
     * {@code rules-src/package-standards.json}'s {@code companionByVersion} wrapped in as
     * {@code CompanionDomainsProvider}; {@code none} keeps the scenario on the bare product, the
     * R10 no-companion SKIP path). {@code null} when the scenario does not say — the host decides.
     * The only accepted value is {@link #COMPANION_NONE}.
     */
    @Nullable
    String companion;

    /** The one accepted {@code companion=} value: no companion product for this scenario. */
    public static final String COMPANION_NONE = "none";

    /** Whether the scenario opts out of the host's declared companion product. */
    public boolean declinesCompanion()
    {
        return COMPANION_NONE.equals(companion);
    }
}
