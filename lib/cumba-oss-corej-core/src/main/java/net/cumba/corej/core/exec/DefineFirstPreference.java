package net.cumba.corej.core.exec;

/**
 * The run's {@code corej.defineFirst} preference: whether a declared ADaM data structure or
 * subclass (Define-XML, then the library) wins over the column heuristic. A run policy, not
 * standards information, so it stays with the engine while the value-keyed ADaM detectors move to
 * the metadata store (PLAN-metadata-store-split D7). Every caller of the four-argument
 * {@code AdamDataStructureDetector.detect} / {@code AdamSubclassDetector.resolve} overloads reads
 * it here ({@code AdamStructureContext}, {@code DatasetRuleResolver}, the {@code .cdt} suites'
 * pre-gate).
 *
 * <p>
 * <b>Why declared-before-inferred.</b> Not merely "a declaration is authority": <em>reclassifying
 * by columns hides a defect</em>. If a sponsor declares {@code BASIC DATA
 * STRUCTURE} and the data carries a popPK signature, a columns-first engine silently applies the
 * popPK rules and thereby masks the fact that the declaration and the data disagree — which is
 * itself a conformance finding. A conformance engine validates data against what the sponsor
 * declared and <em>reports</em> the mismatch; it does not quietly re-declare on the sponsor's
 * behalf. Fix #119 shipped the preference defaulting to {@code false}; Fix #154 (decision
 * D21-remainder, 2026-08-05) flipped it.
 * </p>
 */
public final class DefineFirstPreference
{

    /** The system property carrying the preference — see {@link #get()}. */
    public static final String PROPERTY = "corej.defineFirst";

    private DefineFirstPreference()
    {
    }


    /**
     * The process-wide {@code corej.defineFirst} preference — <b>{@code true} by default since Fix
     * #154</b>.
     *
     * <p>
     * Note the deliberate asymmetry with {@link Boolean#getBoolean}: the property is
     * <b>opt-out</b>, so anything other than an explicit (case-insensitive, trimmed) {@code false}
     * — including an absent, blank or unparseable value — means define-first.
     * {@code -Dcorej.defineFirst=false} restores the pre-Fix-#154 columns-first behaviour.
     * </p>
     *
     * @return {@code true} unless the property is explicitly set to {@code false}
     */
    public static boolean get()
    {
        String value = System.getProperty(PROPERTY);
        return value == null || !"false".equalsIgnoreCase(value.trim());
    }
}
