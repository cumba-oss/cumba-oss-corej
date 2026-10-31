package net.cumba.corej.define.conformance.xsd;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.define.conformance.report.Category;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.report.Severity;
import org.jspecify.annotations.Nullable;

/**
 * Maps XSD pre-pass problems onto PMDA Define-XML rule ids (plan §3.5 step 3, PMDA §2.5 cat. 1).
 * The JDK validator's {@code SAXParseException} message starts with the stable Xerces error key
 * (empirically verified, e.g. {@code "cvc-complex-type.4: Attribute 'Mandatory' must appear on
 * element 'ItemRef'."}), so classification pattern-matches on those key prefixes:
 *
 * <p>
 * ⚠ Only the key is stable, not the prose after it: JDK Xerces renders that in the JVM's default
 * locale ({@code "cvc-complex-type.4: Attribut 'Mandatory' muss in Element 'ItemRef' vorkommen."}
 * on a German machine), and its {@code locale} property is accepted and ignored, so English cannot
 * be forced. Nothing here may therefore match English words. The one datum read from the prose, the
 * simple type of a {@code cvc-attribute.3} / {@code cvc-datatype-valid.1.2.1} error, is taken as
 * the <em>last</em> quoted token, which is the type in every locale the JDK ships (measured over
 * all 11; Italian quotes it in {@code "…"}). Matching English text here once sent every invalid
 * integer or datetime on a non-English JVM to the Reject-severity catch-all {@code PMDA-DD0001}.
 * </p>
 *
 * <ul>
 * <li>fatal naming {@code accessExternalDTD} (the hardened validator refused an external DTD or
 * entity — no well-formedness fault) → {@link #GENERIC_RULE_ID} (Error)</li>
 * <li>any other fatal (well-formedness, no cvc key) → {@code PMDA-OD0001} (Reject)</li>
 * <li>{@code cvc-elt.1*} (undeclared root element) → {@code PMDA-OD0012} (Reject)</li>
 * <li>{@code cvc-complex-type.3.2*} (attribute not allowed) → {@code PMDA-DD0004} (Warning)</li>
 * <li>{@code cvc-complex-type.4*} (missing required attribute) → {@code PMDA-DD0003} (Reject)</li>
 * <li>{@code cvc-complex-type.2.4.b} (incomplete content) → {@code PMDA-DD0006} (Reject)</li>
 * <li>other {@code cvc-complex-type.2.4*} (invalid/mis-ordered content) → {@code PMDA-DD0007}
 * (Warning). {@code PMDA-DD0008} ("element in wrong position") is <b>not</b> emitted here: Xerces
 * reports unknown elements and mis-ordered elements through the identical
 * {@code cvc-complex-type.2.4.a} message — the sheet's DD0007 message is that Xerces text verbatim,
 * so DD0007 is the source-true id for both. (DD0008's ordering semantics are covered by the
 * CDISC-sheet global ordering rule, its sheet twin.)</li>
 * <li>{@code cvc-attribute.3}/{@code cvc-datatype-valid.1.2.1} whose reported simple type contains
 * {@code integer} → {@code PMDA-OD0013}, contains {@code datetime} → {@code PMDA-OD0017} (both
 * Warning). Xerces reports one bad value twice (datatype + attribute view) at the same location;
 * the classifier deduplicates on (rule, line, column), preferring the {@code cvc-attribute.3}
 * message because it names the attribute and element.</li>
 * <li>any other <b>error</b> → {@code PMDA-DD0001}, the sheet's own "schema validation issue not
 * covered by one of the other rules" catch-all (Reject).</li>
 * <li>any unmatched parser <b>warning</b> → {@link #GENERIC_RULE_ID} with severity Warning: parser
 * warnings are not schema violations, so pinning the Reject-severity DD0001 on them would overstate
 * them. (Phase 7 may also remap the catch-all to {@link #GENERIC_RULE_ID} when running in
 * CDISC-only scope, per plan §3.5.)</li>
 * </ul>
 *
 * All findings carry {@code category = XSD} (plan §3.5 step 3), the sheet's severity, a message of
 * the form {@code "<sheet MESSAGE>: <SAX detail>"}, the SAX line/column, and no element/xpath.
 */
public final class SaxErrorClassifier
{

    /** Generic rule id for findings not attributable to a PMDA sheet row. */
    public static final String GENERIC_RULE_ID = "DEFINE-XML-XSD";

    /**
     * The JAXP property name the JDK parser quotes verbatim in its refusal to load an external DTD
     * or entity ({@code XMLConstants.ACCESS_EXTERNAL_DTD}) — literal in all 11 JDK locales, so the
     * refusal is recognised by it rather than by English text.
     */
    static final String EXTERNAL_DTD_PROPERTY = "accessExternalDTD";

    /**
     * The last token quoted in {@code '…'} or {@code "…"}: in every JDK locale this is the simple
     * type Xerces names in a {@code cvc-attribute.3} / {@code cvc-datatype-valid.1.2.1} message
     * ({@code "… its type, 'integer'."}, {@code "… hat keinen gültigen Typ 'integer'."},
     * {@code "… valido per "integer"."}). Anchored at the END on purpose: Italian and French put
     * apostrophes inside ordinary words ({@code dell'attributo}, {@code n'est}), so a match
     * searched from the start would pair the wrong quotes.
     */
    private static final Pattern LAST_QUOTED_TOKEN = Pattern.compile("['\"]([^'\"]+)['\"][^'\"]*$");

    private SaxErrorClassifier()
    {
    }


    /**
     * Classifies every collected problem into one {@code ConformanceFinding}, deduplicating the
     * double-reported datatype violations on (rule id, line, column).
     */
    public static List<ConformanceFinding> toFindings(List<SaxProblem> aProblems)
    {
        Map<String, ConformanceFinding> byLocation = new LinkedHashMap<>();
        for (SaxProblem problem : aProblems)
        {
            ConformanceFinding finding = classify(problem);
            String key = finding.getRuleId() + "@" + problem.line() + ":" + problem.column();
            ConformanceFinding previous = byLocation.get(key);
            if (previous == null || problem.message().startsWith("cvc-attribute.3"))
            {
                byLocation.put(key, finding);
            }
        }
        return List.copyOf(byLocation.values());
    }


    /** Classifies a single problem (no deduplication). */
    static ConformanceFinding classify(SaxProblem aProblem)
    {
        String message = aProblem.message();
        if (aProblem.kind() == SaxProblem.Kind.FATAL && message.contains(EXTERNAL_DTD_PROPERTY))
        {
            // DD-R1: the hardened validator refusing to fetch an external DTD / entity is not a
            // well-formedness fault of the document — PMDA-OD0001 Reject would mislabel it
            return finding(aProblem, GENERIC_RULE_ID, Severity.ERROR,
                    "external DTD/entity not loaded (XXE hardening); schema validation stopped");
        }
        if (aProblem.kind() == SaxProblem.Kind.FATAL)
        {
            return finding(aProblem, "PMDA-OD0001", Severity.REJECT, "XML is not well-formed");
        }
        if (message.startsWith("cvc-elt.1"))
        {
            return finding(aProblem, "PMDA-OD0012", Severity.REJECT, "Invalid root element");
        }
        if (message.startsWith("cvc-complex-type.3.2"))
        {
            return finding(aProblem, "PMDA-DD0004", Severity.WARNING,
                    "Attribute <attribute> is not allowed to appear in element <element>");
        }
        if (message.startsWith("cvc-complex-type.4"))
        {
            return finding(aProblem, "PMDA-DD0003", Severity.REJECT,
                    "Missing required <attribute> value for <object>");
        }
        if (message.startsWith("cvc-complex-type.2.4.b"))
        {
            return finding(aProblem, "PMDA-DD0006", Severity.REJECT,
                    "Missing required <element> value");
        }
        if (message.startsWith("cvc-complex-type.2.4"))
        {
            return finding(aProblem, "PMDA-DD0007", Severity.WARNING,
                    "Invalid content was found starting with element <element>");
        }
        String simpleType = reportedSimpleType(message);
        if (simpleType != null)
        {
            String lower = simpleType.toLowerCase(Locale.ROOT);
            if (lower.contains("integer"))
            {
                return finding(aProblem, "PMDA-OD0013", Severity.WARNING,
                        "Invalid integer value for <attribute>");
            }
            if (lower.contains("datetime"))
            {
                return finding(aProblem, "PMDA-OD0017", Severity.WARNING,
                        "Invalid datetime value for <attribute>");
            }
        }
        if (aProblem.kind() == SaxProblem.Kind.WARNING)
        {
            return finding(aProblem, GENERIC_RULE_ID, Severity.WARNING,
                    "XML schema validation warning");
        }
        return finding(aProblem, "PMDA-DD0001", Severity.REJECT,
                "XML schema validation issue within Define.xml");
    }


    /** The simple type Xerces quoted in a datatype-violation message, or {@code null}. */
    private static @Nullable String reportedSimpleType(String aMessage)
    {
        // Exactly the two keys the English-prose regexes used to reach: cvc-datatype-valid.1.2.2 /
        // .1.2.3 (list / union types, e.g. ODM's durationDatetime) keep landing on the catch-all.
        if (!aMessage.startsWith("cvc-attribute.3")
                && !aMessage.startsWith("cvc-datatype-valid.1.2.1"))
        {
            return null;
        }
        Matcher matcher = LAST_QUOTED_TOKEN.matcher(aMessage);
        return matcher.find() ? matcher.group(1) : null;
    }


    private static ConformanceFinding finding(SaxProblem aProblem, String aRuleId,
            Severity aSeverity, String aSheetMessage)
    {
        return ConformanceFinding.builder() //
                .ruleId(aRuleId) //
                .category(Category.XSD) //
                .severity(aSeverity) //
                .message(aSheetMessage + ": " + aProblem.message()) //
                .line(aProblem.line()) //
                .column(aProblem.column()) //
                .build();
    }

}
