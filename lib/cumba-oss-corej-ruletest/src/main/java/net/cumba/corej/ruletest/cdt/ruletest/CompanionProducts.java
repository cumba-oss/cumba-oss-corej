package net.cumba.corej.ruletest.cdt.ruletest;

import java.util.List;

/**
 * The host's packaging knowledge a {@code #library-ref} scenario cannot carry
 * ({@code PLAN-corej-engine-followups-0e} D11): which companion products a rules package at
 * {@code (standard, version)} declares — in production {@code rules-src/package-standards.json}'s
 * {@code companionByVersion}, appended to the run's effective metadata products (R7) and wrapped in
 * by {@code CompanionSdtmDefaults.wrap}. The corpus hands its {@code PackageStandardsMap} in; a
 * host without packaging data hands {@code null} and no companion is wrapped (the R10 SKIP path).
 *
 * <p>
 * ⛔ The runner never reads the corpus's files: the mapping is <b>handed in</b>, exactly as the
 * metadata store is ({@link RunEnvironment}).
 * </p>
 */
@FunctionalInterface
public interface CompanionProducts
{

    /**
     * The companion products of the package written for {@code aStandard} / {@code aVersion}.
     *
     * @param aStandard
     *            the {@code #library-ref} standard token, e.g. {@code adamig}
     * @param aVersion
     *            the version token, e.g. {@code 1-3}
     * @return the companion products as resolved {@code standards/...} keys, in declaration order;
     *         empty when the package declares none
     */
    List<String> companionKeys(String aStandard, String aVersion);
}
