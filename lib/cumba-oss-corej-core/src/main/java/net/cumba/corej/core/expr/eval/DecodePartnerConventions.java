package net.cumba.corej.core.expr.eval;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The <b>closed table of decode pairs the plain suffix cannot tell</b>
 * ({@code PLAN-engine-gap-vlm-decode-partner-pairs}, engine gap G-604 / EG-7): the second step of
 * the shared partner resolver {@link ExprCompiler#resolvePartner}, consulted only when stripping
 * {@code NUM} / {@code CD} / {@code N} found no column. Keyed by the <b>code</b> variable; every
 * entry is an IG spelling (or, for the two-digit index, the catalog's inference named below) —
 * <b>nothing is inferred here</b>, so a name no row matches has no conventional partner.
 *
 * <ul>
 * <li><b>The four ADaMIG {@code (C)} secondaries</b> (ADaMIG 1.3 §3.1.1 item 6, p. 15:47–51: in a
 * pair <i>"the primary or most commonly used variable does not have the suffix or extension (i.e.,
 * N for numeric or C for character)"</i>): {@code AVAL}→{@code AVALC} (p. 39:12), {@code BASE}→
 * {@code BASEC} (p. 39:37), {@code APERIOD}→{@code APERIODC} (p. 35:45), {@code ASPER}→
 * {@code ASPERC} (p. 35:53). A closed list of four, not a general {@code X}→{@code XC} rule, which
 * would also propose {@code TRTPNC} or {@code LBSTRESNC}.</li>
 * <li><b>The BDS shortened numeric names</b> (item 7, p. 16:8–9: <i>"the last character may be
 * removed prior to appending the N"</i>), the index {@code y} carried, never re-numbered:
 * {@code AVALCAyN}→{@code AVALCATy}, {@code BASECAyN}→{@code BASECATy}, {@code PCHGCAyN}→
 * {@code PCHGCATy}, {@code BCHGCAyN}→{@code BCHGCATy}, {@code PBCHGCyN}→{@code PBCHGCAy},
 * {@code MCRITyMN}→{@code MCRITyML} ({@code BASECAyN}: <i>"There must be a one-to-one relationship
 * between BASECAyN and BASECATy within a parameter"</i>, p. 39:49–50). Catalog ruling Q93.e: a
 * truncation is exact, never derived by stripping.</li>
 * <li><b>The two-digit index spellings</b> ({@code y} 10–99) the catalog infers for
 * {@code COREJ-ADAM-0250} ({@code catalog/adam/BDS.md}, Inference G13.1 / {@code O-116}: the
 * truncated numeric drops the letters before the index, its character partner is accepted in any of
 * its forms), in the order that rule's Check names them: {@code AVALCyN}, {@code BASECyN},
 * {@code CHGCAyN}, {@code PCHGCyN}, {@code BCHGCyN}, {@code PBCHGyN}, {@code MCRIyMN}.</li>
 * <li><b>The tabulation pairs no suffix tells</b>: {@code ETCD}→{@code ELEMENT} (SDTMIG 3.4 SE, p.
 * 80:9: <i>"ETCD (the companion to ELEMENT)"</i>; SENDIG 3.1 p. 48:74) and {@code QNAM}→
 * {@code QLABEL} (SUPP--, p. 432:66–70: <i>"This is the long name or label associated with
 * QNAM"</i>; SENDIG 3.1 p. 224:40).</li>
 * </ul>
 *
 * <p>
 * ⛔ <b>{@code xFN}→{@code xFL} is deliberately ABSENT</b> (RV-EG7 HIGH-1). The value-level path has
 * no metadata to confirm a pair by (every candidate is {@code UNKNOWN}), ADaMIG item 8 fixes
 * {@code *FL} to {@code Y} / {@code N}, and a define may legitimately decode the numeric flag as a
 * label (the CDISC pilot binds {@code CRIT1FN} to {@code 0 = No, 1 = Yes}), so pairing by name
 * would fire on every row of conforming data. The pair stays unjudged with the catalog's open
 * question X1-OQ1; {@code DecodePartnerConventionsTest} and the corpus scenario
 * {@code noViolation_flag_decoded_yes_no} pin the absence.
 * </p>
 *
 * <p>
 * Names are matched ignoring letter case (register CIT §1) and answered in the CDISC upper-case
 * spelling; the resolver looks each up as a column and names it in the dataset's own spelling.
 * </p>
 */
final class DecodePartnerConventions
{

    /** The exact rows: the four {@code (C)} secondaries and the two tabulation pairs. */
    private static final Map<String, List<String>> EXACT = Map.of("AVAL", List.of("AVALC"), "BASE",
            List.of("BASEC"), "APERIOD", List.of("APERIODC"), "ASPER", List.of("ASPERC"), "ETCD",
            List.of("ELEMENT"), "QNAM", List.of("QLABEL"));

    /** One index-carrying row: the code variable's shape and its partners' templates. */
    private record IndexedRow(Pattern code, List<String> partners)
    {
    }

    /** The one-digit IG index of the BDS names (ADaMIG: {@code y} = 1, 2, …). */
    private static final String Y = "([1-9][0-9]?)";

    /** The two-digit index (10–99) of the catalog's truncated spellings. */
    private static final String YY = "([1-9][0-9])";

    /**
     * The index-carrying rows, in table order; {@code {y}} in a template is the code variable's
     * index. The one- and two-digit shapes cannot both match a name (the two-digit ones put the
     * index where the one-digit ones carry a letter).
     */
    private static final List<IndexedRow> INDEXED = List.of(row("AVALCA" + Y + "N", "AVALCAT{y}"),
            row("BASECA" + Y + "N", "BASECAT{y}"), row("PCHGCA" + Y + "N", "PCHGCAT{y}"),
            row("BCHGCA" + Y + "N", "BCHGCAT{y}"), row("PBCHGC" + Y + "N", "PBCHGCA{y}"),
            row("MCRIT" + Y + "MN", "MCRIT{y}ML"),
            row("AVALC" + YY + "N", "AVALCAT{y}", "AVALCA{y}", "AVALC{y}"),
            row("BASEC" + YY + "N", "BASECAT{y}", "BASECA{y}", "BASEC{y}"),
            row("CHGCA" + YY + "N", "CHGCAT{y}", "CHGCA{y}"),
            row("PCHGC" + YY + "N", "PCHGCAT{y}", "PCHGCA{y}", "PCHGC{y}"),
            row("BCHGC" + YY + "N", "BCHGCAT{y}", "BCHGCA{y}", "BCHGC{y}"),
            row("PBCHG" + YY + "N", "PBCHGCA{y}", "PBCHGC{y}", "PBCHG{y}"),
            row("MCRI" + YY + "MN", "MCRIT{y}ML", "MCRI{y}ML"));

    private DecodePartnerConventions()
    {
    }


    private static IndexedRow row(String code, String... partners)
    {
        return new IndexedRow(Pattern.compile(code), List.of(partners));
    }


    /**
     * The conventional decode partners of {@code codeVar}, in the order the resolver tries them;
     * the empty list when the closed table has no row for it ({@code TRTPN}, {@code LBSTRESN},
     * {@code CRIT1FN}, …).
     *
     * @param codeVar
     *            the code variable, in any letter case
     * @return the candidate partner names, upper case
     */
    static List<String> partnersOf(String codeVar)
    {
        String name = codeVar.toUpperCase(Locale.ROOT);
        List<String> exact = EXACT.get(name);
        if (exact != null)
        {
            return exact;
        }
        for (IndexedRow r : INDEXED)
        {
            Matcher m = r.code().matcher(name);
            if (m.matches())
            {
                String y = m.group(1);
                return r.partners().stream().map(t -> t.replace("{y}", y)).toList();
            }
        }
        return List.of();
    }
}
