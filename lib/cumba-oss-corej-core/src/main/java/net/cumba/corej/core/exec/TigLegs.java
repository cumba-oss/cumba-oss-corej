package net.cumba.corej.core.exec;

import java.util.Locale;
import net.cumba.datatable.merge.MergeStandard;
import org.jspecify.annotations.Nullable;

/**
 * {@code PLAN-engine-tig-standard-runs} TX-D6 — the one table that answers "which IG family does a
 * TIG leg read as?" for the readers that decide a family from a standard's name.
 *
 * <p>
 * A run whose own standard is {@code tig} carries its leg in the version every TIG provider is
 * built with: {@code <v>/<leg>} (TX-D5, e.g. {@code 1-0/send}), the tail of the store key
 * {@code standards/tig/<v>/<leg>}. Each leg reads as its family's IG (TX-Q2 (a), owner 2026-11-11):
 * </p>
 * <ul>
 * <li>{@code sdtm} ⇒ {@code sdtmig}</li>
 * <li>{@code send} ⇒ {@code sendig} (SDTM-kind, with the SEND CT root, exactly as a SENDIG
 * run)</li>
 * <li>{@code cdash} ⇒ {@code cdashig}</li>
 * <li>{@code adam} ⇒ {@code adamig}</li>
 * </ul>
 * <p>
 * Any other leg has no family ({@code null}): such a run fails closed (not served). A standard
 * other than {@code tig} is its own family and passes through unchanged, so a reader that adopts
 * {@link #familyOf} keeps every non-TIG answer it gave before.
 * </p>
 *
 * <p>
 * Readers: {@code StudyValidationService} (the run's kind, CT roots and merge standard,
 * {@link #mergeStandardOf}), {@link LibraryLists} ({@code valid_codelist_dates()} without types),
 * {@link CodelistAttributes} (the Trial Summary CT package of {@code get_codelist_attributes}),
 * {@code MetadataLibraryProvider} (the dataset-class ladder's family) and the {@code .cdt}
 * harness's {@code #library-ref} / {@code #run-product} resolution.
 * </p>
 */
public final class TigLegs
{

    /** The standard name of every TIG run and product ({@code standards/tig/<v>/<leg>}). */
    public static final String TIG = "tig";

    /** The TIG SDTM leg. */
    public static final String SDTM = "sdtm";

    /** The TIG SEND leg. */
    public static final String SEND = "send";

    /** The TIG CDASH leg. */
    public static final String CDASH = "cdash";

    /** The TIG ADaM leg. */
    public static final String ADAM = "adam";

    private TigLegs()
    {
    }


    /**
     * Whether {@code aStandard} is the TIG standard ({@code tig}, case-insensitive).
     *
     * @param aStandard
     *            a standard name, may be {@code null}
     * @return {@code true} for {@code tig}
     */
    public static boolean isTig(@Nullable String aStandard)
    {
        return aStandard != null && TIG.equals(aStandard.strip().toLowerCase(Locale.ROOT));
    }


    /**
     * The leg of a leg-qualified TIG version: {@code 1-0/send} ⇒ {@code send}. A version without a
     * leg segment ({@code 1-0}) has none.
     *
     * @param aVersion
     *            a provider or run version, may be {@code null}
     * @return the lower-case leg, or {@code null}
     */
    public static @Nullable String legOf(@Nullable String aVersion)
    {
        if (aVersion == null)
        {
            return null;
        }
        String v = aVersion.strip();
        int slash = v.lastIndexOf('/');
        if (slash < 0 || slash == v.length() - 1)
        {
            return null;
        }
        return v.substring(slash + 1).toLowerCase(Locale.ROOT);
    }


    /**
     * The IG family a TIG leg reads as (TX-D2), or {@code null} for a leg that has none.
     *
     * @param aLeg
     *            {@code sdtm}, {@code send}, {@code cdash} or {@code adam} (case-insensitive); may
     *            be {@code null}
     * @return {@code sdtmig}, {@code sendig}, {@code cdashig}, {@code adamig}, or {@code null}
     */
    public static @Nullable String familyOfLeg(@Nullable String aLeg)
    {
        if (aLeg == null)
        {
            return null;
        }
        return switch (aLeg.strip().toLowerCase(Locale.ROOT))
        {
        case SDTM -> "sdtmig";
        case SEND -> "sendig";
        case CDASH -> "cdashig";
        case ADAM -> "adamig";
        default -> null;
        };
    }


    /**
     * The family a provider's {@code (standard, version)} reads as: for {@code tig}, the family of
     * the leg its version carries ({@link #legOf}, {@link #familyOfLeg}) — {@code null} when the
     * version names no known leg; any other standard is its own family, returned unchanged.
     *
     * @param aStandard
     *            the provider's or run's standard, may be {@code null}
     * @param aVersion
     *            its version ({@code <v>/<leg>} for a TIG provider), may be {@code null}
     * @return the family name to decide by, or {@code null}
     */
    public static @Nullable String familyOf(@Nullable String aStandard, @Nullable String aVersion)
    {
        return isTig(aStandard) ? familyOfLeg(legOf(aVersion)) : aStandard;
    }


    /**
     * The standard a provider's or run's {@code (standard, version)} reads its {@code SUPP--} and
     * {@code RELREC} datasets under: for {@code tig}, its leg's family by name alone
     * ({@link #familyOfLeg}; the version names the TIG, not the leg's IG); any other standard by
     * name and version ({@link MergeStandard#ofStandard}: SENDIG 3.0 is
     * {@link MergeStandard#SEND_3_0}, EG-CG-W5R-1). The one mapping the run and the {@code .cdt}
     * harness share.
     *
     * @param aStandard
     *            the provider's or run's standard, may be {@code null}
     * @param aVersion
     *            its version, may be {@code null}; not read for {@code tig}
     * @param aLeg
     *            the TIG leg ({@code send} …; {@link #legOf} of a provider's version), may be
     *            {@code null}; read for {@code tig} only
     * @return the merge standard, never null
     */
    public static MergeStandard mergeStandardOf(@Nullable String aStandard,
            @Nullable String aVersion, @Nullable String aLeg)
    {
        if (isTig(aStandard))
        {
            return MergeStandard.ofStandardName(familyOfLeg(aLeg));
        }
        return MergeStandard.ofStandard(aStandard, aVersion);
    }


    /**
     * The leg-qualified version every TIG provider is built with (TX-D5): {@code 1-0} +
     * {@code send} ⇒ {@code 1-0/send}. Without a leg the version is returned as it is.
     *
     * @param aVersion
     *            the run version ({@code 1-0})
     * @param aLeg
     *            the run's leg, may be {@code null}
     * @return {@code <version>/<leg>}, or {@code aVersion}
     */
    public static String legQualified(String aVersion, @Nullable String aLeg)
    {
        return aLeg == null || aLeg.isBlank() ? aVersion
                : aVersion + "/" + aLeg.strip().toLowerCase(Locale.ROOT);
    }
}
