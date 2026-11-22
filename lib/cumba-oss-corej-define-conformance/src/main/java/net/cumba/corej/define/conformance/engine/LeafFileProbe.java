package net.cumba.corej.define.conformance.engine;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The existence probe behind the referenced-file checks ({@code referenced_file_exists},
 * {@code stylesheet_file_exists}: PMDA DD0084 / DD0085): asked whether a {@code def:leaf} or
 * stylesheet href, resolved inside the submission folder, names a regular file. The engine keeps
 * its own lexical guard (an href escaping the folder is missing without a probe) and asks the probe
 * exactly the resolved path.
 *
 * <p>
 * The engine is policy-free: {@link #DEFAULT} answers as the engine always did -
 * {@link Files#isRegularFile} following links, so a staging layout whose leaf is a link to the
 * production dataset is present. A host that bounds what the run may reach - the restricted SSH
 * daemon's runner - installs a probe of its own through
 * {@link DefineConformanceInput.Builder#leafFileProbe}, which checks the location first and answers
 * a refused one as missing (PLAN-bugfix-derived-locations-remaining-routes DL-D11).
 * </p>
 */
@FunctionalInterface
public interface LeafFileProbe
{

    /** Today's answer: a regular file, links followed. */
    LeafFileProbe DEFAULT = Files::isRegularFile;

    /**
     * Whether the resolved href names a regular file.
     *
     * @param aResolved
     *            the href resolved against the submission folder and normalised; inside the folder
     *            lexically.
     * @return {@code true} when the file is present.
     */
    boolean isFile(Path aResolved);
}
