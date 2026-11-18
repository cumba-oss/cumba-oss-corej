package net.cumba.corej.define.conformance.xsd;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.cdisc.define.DefineXmlConverter;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * The complete pre-pass over a raw define.xml (plan §3.5), in one call: raw-document checks
 * ({@link RawDocumentChecks}), version detection
 * ({@link DefineXmlConverter#detectVersion(Document)}), XSD validation against the version-matching
 * vendored schema ({@link XsdValidator}), and SAX→PMDA-id classification
 * ({@link SaxErrorClassifier}). Phase 7's {@code DefineConformanceEngine} consumes the
 * {@link Result} and then <b>always still runs</b> the rule engine afterwards (best-effort, plan
 * §3.5 step 4) — the pre-pass gates nothing.
 *
 * <p>
 * Version gate (plan §3.5 step 5): {@code V2_1} and {@code V2_0} documents are validated against
 * their own schema package. When the version cannot be detected the 2.1 schema (the newest) is
 * used. Explicitly detected {@code V1_0} documents are outside the validator's scope (plan §2.5:
 * the PMDA sheet's applicability columns cover 2.0/2.1 only; no 1.0 schema is vendored) — for them
 * only the raw XML-declaration check runs, and the caller sees the detected version in the
 * {@link Result} and can report the scope decision. A document carrying a DOCTYPE, which the
 * hardened DOM parse refuses, still has its version detected by a DOCTYPE-ignoring sniff (DD-Q1 of
 * {@code PLAN-bugfix-define-doctype-refusal}), so it is validated against its own schema.
 * </p>
 */
public final class DefinePrePass
{

    private static final System.Logger LOGGER = System.getLogger(DefinePrePass.class.getName());

    /** The JDK XML property that makes a parser skip a DOCTYPE ({@code ignore}). */
    private static final String DTD_SUPPORT_PROPERTY = "jdk.xml.dtd.support";

    private DefinePrePass()
    {
    }

    /**
     * Pre-pass outcome: the detected Define-XML version ({@code null} when detection failed — for
     * example on a document that is not well-formed) and every pre-pass finding, in emission order
     * (raw checks first, then schema findings in document order).
     */
    public record Result(DefineXmlConverter.@Nullable Version version,
            List<ConformanceFinding> findings)
    {

        public Result
        {
            findings = List.copyOf(findings);
        }

    }

    /** Runs the pre-pass on an in-memory define.xml document. */
    public static Result run(byte[] aDocumentBytes)
    {
        List<ConformanceFinding> findings = new ArrayList<>();
        RawDocumentChecks.xmlDeclaration(aDocumentBytes).ifPresent(findings::add);
        RawDocumentChecks.xmlEncoding(aDocumentBytes).ifPresent(findings::add);

        Document document = parseQuietly(aDocumentBytes);
        DefineXmlConverter.Version version = document == null ? sniffVersion(aDocumentBytes)
                : DefineXmlConverter.detectVersion(document);
        if (version == DefineXmlConverter.Version.V1_0)
        {
            return new Result(version, findings);
        }

        DefineXmlConverter.Version effective = version == null ? DefineXmlConverter.Version.V2_1
                : version;
        if (document != null)
        {
            findings.addAll(RawDocumentChecks.namespaceDeclarations(document, effective));
        }
        findings.addAll(
                SaxErrorClassifier.toFindings(XsdValidator.validate(aDocumentBytes, effective)));
        return new Result(version, findings);
    }


    /**
     * DOM parse for version detection and the namespace check; a document that cannot be parsed
     * (not well-formed, DOCTYPE, …) yields {@code null} — the XSD validation pass still runs on the
     * raw bytes and reports the same problem as a classified fatal, and the version of a document
     * refused for its DOCTYPE still comes from {@link #sniffVersion}.
     */
    private static @Nullable Document parseQuietly(byte[] aDocumentBytes)
    {
        try
        {
            return DefineDomIo.parse(new ByteArrayInputStream(aDocumentBytes));
        }
        catch (IOException | ParserConfigurationException | SAXException _)
        {
            return null;
        }
    }


    /**
     * The version of a document the hardened DOM parse refused (DD-Q1 (a) of
     * {@code PLAN-bugfix-define-doctype-refusal}): a DOCTYPE-carrying define is otherwise labelled
     * and schema-checked as 2.1 whatever it is. Read from a second parse that skips the DOCTYPE
     * entirely ({@link #versionSniffFactory}); its document serves version detection only and is
     * dropped. A document the sniff cannot parse either (not well-formed, or using an entity the
     * skipped DOCTYPE would have declared) has no detected version, as before; so has one the JDK
     * parser fails on unchecked (a bare {@code <!DOCTYPE ODM>}: logged at DEBUG). A Define-XML 1.0
     * document with a DOCTYPE is thereby recognised and takes the engine's out-of-scope path.
     */
    private static DefineXmlConverter.@Nullable Version sniffVersion(byte[] aDocumentBytes)
    {
        DocumentBuilder builder;
        try
        {
            builder = versionSniffFactory().newDocumentBuilder();
        }
        catch (ParserConfigurationException e)
        {
            throw new IllegalStateException("cannot harden the Define-XML version sniff", e);
        }
        builder.setErrorHandler(new DefaultHandler());
        Document sniffed;
        try
        {
            sniffed = builder.parse(new ByteArrayInputStream(aDocumentBytes));
        }
        catch (IOException | SAXException _)
        {
            return null;
        }
        catch (RuntimeException e)
        {
            // the JDK parser itself fails unchecked on some well-formed input: a bare
            // <!DOCTYPE ODM> (no external id, no internal subset) with the DOCTYPE ignored throws
            // a NullPointerException inside Xerces (JDK 25). That is no detected version, never a
            // failure of the run; only the parse call is guarded, so our own code still fails
            // loudly
            LOGGER.log(System.Logger.Level.DEBUG,
                    "The Define-XML version sniff failed inside the JDK parser; no version detected",
                    e);
            return null;
        }
        return DefineXmlConverter.detectVersion(sniffed);
    }


    /**
     * The version sniff's parser, configured strictly LESS exposed than {@link XsdValidator}'s
     * (which already parses the same bytes with secure processing and no external DTD or schema
     * access): the same three settings, plus {@code jdk.xml.dtd.support=ignore} — the DOCTYPE is
     * skipped entirely, so no internal-subset entity is ever declared or expanded and no external
     * DTD is loaded — XInclude off, namespace-aware. {@code disallow-doctype-decl} stays unset:
     * with {@code ignore} the DOCTYPE is not reported, not refused.
     *
     * @return the configured factory
     * @throws IllegalStateException
     *             when the JDK parser refuses one of the settings (an environment fault)
     */
    static DocumentBuilderFactory versionSniffFactory()
    {
        // newDefaultInstance, not newInstance: the JDK's own implementation, the one whose
        // jdk.xml.dtd.support handling the step-0 test verifies — never a provider a classpath
        // jar might register through the service loader
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
        try
        {
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute(DTD_SUPPORT_PROPERTY, "ignore");
            factory.setXIncludeAware(false);
        }
        catch (ParserConfigurationException | IllegalArgumentException e)
        {
            throw new IllegalStateException("cannot harden the Define-XML version sniff", e);
        }
        return factory;
    }

}
