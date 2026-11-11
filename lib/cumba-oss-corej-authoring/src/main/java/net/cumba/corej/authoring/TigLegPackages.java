package net.cumba.corej.authoring;

import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * {@code PLAN-engine-tig-standard-runs} TX-D7 / PN-C11 — the package identity of a TIG rule: a TIG
 * rule package is <b>per leg</b>, its standard {@code TIG-<LEG>} and its version the TIG version
 * ({@code TIG-SDTM 1.0} ⇒ file {@code rules-<family>-tig-sdtm-1-0}).
 *
 * <p>
 * A TIG rule binds {@code Name: "TIG"} with the leg in its {@code Substandard} ({@code SDTM},
 * {@code SEND}, {@code CDASH} or {@code ADaM}); the released rule JSON keeps no {@code Standards}
 * (the release trimmer reduces {@code Authorities}), so the leg reaches a run only through the
 * package the rule is packed into — whose one primary {@code tig/<v>/<leg>} then sets the run's
 * leg, kind, core vocabulary and run standard. The leg rides in the standard token, exactly as
 * {@code SENDIG-DART} / {@code SENDIG-AR} carry theirs, so the package tuple
 * {@code (family, standard, version)}, the manifest entry, the file name and
 * {@code PackageStandardsMap.forPackage(standard, version)} keep their shapes.
 * </p>
 *
 * <p>
 * ⛔ A TIG binding without a {@code Substandard}, or with one that names no TIG leg, has no package:
 * {@link AuthoredRuleAssembler#standardsOf} drops it and
 * {@link AuthoredRuleAssembler#incompleteStandards} reports it, so the corpus packaging refuses the
 * rule by name (TX-G6: a TIG rule always names its leg).
 * </p>
 */
public final class TigLegPackages
{

    /** The authored standard name of every TIG binding. */
    public static final String TIG = "TIG";

    /** The prefix of a TIG leg package's standard token ({@code TIG-SDTM}). */
    public static final String PACKAGE_PREFIX = TIG + "-";

    /** The TIG legs, upper-case as they appear in the package standard token. */
    public static final Set<String> LEGS = Set.of("SDTM", "SEND", "CDASH", "ADAM");

    private TigLegPackages()
    {
    }


    /**
     * Whether an authored standard {@code Name} is the TIG one (case-insensitive).
     *
     * @param aName
     *            a {@code Standards[].Name}, may be {@code null}
     * @return {@code true} for {@code TIG}
     */
    public static boolean isTig(@Nullable String aName)
    {
        return aName != null && TIG.equalsIgnoreCase(aName.strip());
    }


    /**
     * The package standard token of an authored binding: {@code TIG-<LEG>} for a TIG binding naming
     * a known leg, {@code null} for a TIG binding naming none (it has no package), and the name
     * unchanged for any other standard.
     *
     * @param aName
     *            the binding's {@code Name}
     * @param aSubstandard
     *            the binding's {@code Substandard}, may be {@code null}
     * @return the package standard, or {@code null} for a leg-less TIG binding
     */
    public static @Nullable String packageStandard(String aName, @Nullable String aSubstandard)
    {
        if (!isTig(aName))
        {
            return aName;
        }
        if (aSubstandard == null)
        {
            return null;
        }
        String leg = aSubstandard.strip().toUpperCase(Locale.ROOT);
        return LEGS.contains(leg) ? PACKAGE_PREFIX + leg : null;
    }


    /**
     * The lower-case leg of a TIG leg package's standard token ({@code TIG-SEND} ⇒ {@code send}),
     * or {@code null} for any other standard.
     *
     * @param aPackageStandard
     *            a package standard token, may be {@code null}
     * @return the leg, or {@code null}
     */
    public static @Nullable String legOf(@Nullable String aPackageStandard)
    {
        if (aPackageStandard == null)
        {
            return null;
        }
        String s = aPackageStandard.strip().toUpperCase(Locale.ROOT);
        if (!s.startsWith(PACKAGE_PREFIX))
        {
            return null;
        }
        String leg = s.substring(PACKAGE_PREFIX.length());
        return LEGS.contains(leg) ? leg.toLowerCase(Locale.ROOT) : null;
    }
}
