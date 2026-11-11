package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.List;
import java.util.Locale;

import lombok.Builder;
import lombok.Singular;
import lombok.Value;

import net.cumba.corej.core.exec.TigLegs;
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
 * Only {@code standard}, {@code version} (for a TIG ref, {@link #effectiveVersion}),
 * {@code ctPackages} and {@code products} are passed to the store-backed provider factory.
 * {@code defineVersion} is deliberately not modelled (it only labels the report). The run's use
 * case is not a library input either: it filters rules, and a scenario requests it with its own
 * {@code #use-case} directive ({@code PLAN-engine-tig-standard-runs} TX-D9;
 * {@code RuleTestScenario.getUseCase()}), which works with a {@code #library} scenario too.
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
     * Extra ADaM metadata products ({@code product=}, repeatable;
     * {@code PLAN-feature-cdt-multi-product-library-ref}), canonical ({@code adam/<id>} or
     * {@code tig/<v>/adam}, no {@code standards/} prefix), in written order. The declared product
     * list of an ADaM ref is {@code [primary] + [products] + [host companions]} (MP-Q2): the
     * primary ({@code standard} + {@code version}) keeps every role it has — package selection,
     * report conformance, first precedence — and the extras are consulted after it, as a production
     * run's {@code --metadata-products <primary>,<extras>} would. Parse errors (MP-Q4): an extra on
     * a non-ADaM ref, a non-ADaM-family key, the primary itself, a key given twice. An extra the
     * store lacks aborts the scenario {@code PRODUCT_NOT_SERVED}, naming it (MP-Q5). May be empty.
     */
    @Singular
    List<String> products;

    /**
     * The TIG leg ({@code sdtm|send|cdash|adam}, lower-case) of a {@code standard=tig} ref —
     * <b>required</b> there and a parse error on any other standard
     * ({@code PLAN-engine-tig-standard-runs} TX-D9). It selects the leg's store product
     * {@code standards/tig/<v>/<leg>} through the leg family's binding, the leg's CT roots, the
     * scenario's rule package ({@code tig-<leg>-<v>}, PN-C11) and, on the ADaM leg, the companion
     * the {@code TIG-ADAM} package declares — exactly as a validation run of that leg's package.
     * {@code null} on every non-TIG ref.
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


    /** Whether this is a TIG ref ({@code standard=tig}). */
    public boolean isTig()
    {
        return TigLegs.isTig(standard);
    }


    /**
     * The version every store-facing reader uses ({@code PLAN-engine-tig-standard-runs} X-42,
     * TX-D5): a TIG ref's leg-qualified {@code <version>/<leg>} (the store key's tail, as a
     * validation run builds every TIG provider), else {@code getVersion()} — so the resolver, the
     * runner's not-served message and the report's conformance cannot disagree about which product
     * the scenario reads.
     *
     * @return the version to hand the store
     */
    public String effectiveVersion()
    {
        return isTig() ? TigLegs.legQualified(version, substandard) : version;
    }


    /**
     * The family the ref reads as ({@link TigLegs#familyOf}): a TIG ref its leg's ({@code sdtmig},
     * {@code sendig}, {@code cdashig}, {@code adamig}), any other ref its own standard, lower-case.
     *
     * @return the family name, never {@code null} on a parsed ref
     */
    public String family()
    {
        String f = TigLegs.familyOf(standard, effectiveVersion());
        return (f == null ? standard : f).toLowerCase(Locale.ROOT);
    }


    /**
     * The standard token of the rules package the scenario's ref names: a TIG ref its leg package's
     * {@code tig-<leg>} ({@code PLAN-engine-tig-standard-runs} PN-C11 — the stem
     * {@code tig-<leg>-<v>}, the packaging key {@code TIG-<LEG>}), any other ref its standard.
     *
     * @return the package standard token, as written for a non-TIG ref
     */
    public String packageStandard()
    {
        return isTig() && substandard != null
                ? standard + "-" + substandard.toLowerCase(Locale.ROOT)
                : standard;
    }
}
