package net.cumba.corej.define.conformance.xsd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import net.cumba.cdisc.define.DefineXmlConverter;
import net.cumba.corej.define.conformance.report.Category;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.report.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end pre-pass over the {@code xsd-*} fixtures: every expectation below was pinned
 * empirically against the vendored schemas (JDK Xerces) before the fixtures were committed, so a
 * failing assertion means the classifier or the schema packaging drifted — not the fixture.
 *
 * <p>
 * ⚠ Message assertions name only locale-stable parts: the Xerces key ({@code cvc-…}) and the XML
 * names Xerces quotes. The prose around them follows the JVM's default locale (a German machine
 * prints {@code "Attribut 'Mandatory' muss in Element 'ItemRef' vorkommen"}), and the quote style
 * differs by language, so an English phrase or a quoted name made this class red on every
 * non-English build. {@link DefinePrePassLocaleTest} runs the classification under forced locales.
 * </p>
 */
class DefinePrePassTest
{

    private static DefinePrePass.Result run(String aFixture)
    {
        try (InputStream in = DefinePrePassTest.class.getResourceAsStream("/fixtures/" + aFixture))
        {
            return DefinePrePass.run(Objects.requireNonNull(in, aFixture).readAllBytes());
        }
        catch (IOException e)
        {
            throw new UncheckedIOException("cannot load fixture " + aFixture, e);
        }
    }


    /** The finding's message carries every given locale-stable token (a cvc key or an XML name). */
    private static void assertDetail(ConformanceFinding aFinding, String... aTokens)
    {
        for (String token : aTokens)
        {
            assertTrue(aFinding.getMessage().contains(token),
                    () -> "missing '" + token + "' in: " + aFinding.getMessage());
        }
    }


    private static ConformanceFinding sole(DefinePrePass.Result aResult)
    {
        assertEquals(1, aResult.findings().size(), () -> "findings: " + aResult.findings());
        return aResult.findings().get(0);
    }


    @Test
    void cleanDocumentHasNoFindings()
    {
        DefinePrePass.Result result = run("xsd-clean-21.xml");
        assertEquals(DefineXmlConverter.Version.V2_1, result.version());
        assertEquals(List.of(), result.findings());
    }


    private static String fixtureText(String aFixture)
    {
        try (InputStream in = DefinePrePassTest.class.getResourceAsStream("/fixtures/" + aFixture))
        {
            return new String(Objects.requireNonNull(in, aFixture).readAllBytes(),
                    StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            throw new UncheckedIOException("cannot load fixture " + aFixture, e);
        }
    }


    /** {@code aXml} with {@code aDoctype} inserted right after its XML declaration. */
    private static byte[] withDoctype(String aXml, String aDoctype)
    {
        return aXml.replaceFirst("(<\\?xml[^>]*\\?>)", "$1\n" + aDoctype.replace("$", "\\$"))
                .getBytes(StandardCharsets.UTF_8);
    }


    /**
     * E7 step 0 of {@code PLAN-bugfix-define-doctype-refusal}: the JDK parser accepts every setting
     * of the version sniff's factory — the seam the production sniff itself uses, so this checks
     * the real configuration ({@code jdk.xml.dtd.support} is a JDK 22+ property).
     */
    @Test
    void theVersionSniffFactoryAcceptsDtdSupportIgnore()
    {
        assertNotNull(DefinePrePass.versionSniffFactory());
    }


    /**
     * DD-Q1 (a) ({@code PLAN-bugfix-define-doctype-refusal} E7): a document the hardened DOM parse
     * refuses for its DOCTYPE still has its version detected, by the DOCTYPE-ignoring version sniff
     * — so a 2.0 document is schema-checked against 2.0, not mislabelled 2.1 with spurious
     * findings.
     */
    @Test
    void aDoctypeDocumentStillHasItsVersionDetected()
    {
        DefinePrePass.Result twoZero = DefinePrePass
                .run(withDoctype(fixtureText("xsd-clean-20.xml"), "<!DOCTYPE ODM [ ]>"));
        assertEquals(DefineXmlConverter.Version.V2_0, twoZero.version());
        assertEquals(List.of(), twoZero.findings());
        DefinePrePass.Result twoOne = DefinePrePass
                .run(withDoctype(fixtureText("xsd-clean-21.xml"), "<!DOCTYPE ODM [ ]>"));
        assertEquals(DefineXmlConverter.Version.V2_1, twoOne.version());
        assertEquals(List.of(), twoOne.findings());
    }


    /**
     * DD-Q1 (a), review M2 positive arm: a {@code SYSTEM} DOCTYPE is neither loaded nor fatal to
     * the version sniff ({@code jdk.xml.dtd.support=ignore}) — the 2.0 label is right; the schema
     * validator's own external-DTD refusal is a separate finding (DD-R1), not asserted here.
     */
    @Test
    void aSystemDoctypeIsNeitherLoadedNorFatalToTheSniff()
    {
        assertEquals(DefineXmlConverter.Version.V2_0,
                DefinePrePass
                        .run(withDoctype(fixtureText("xsd-clean-20.xml"),
                                "<!DOCTYPE ODM SYSTEM \"http://example.invalid/define.dtd\">"))
                        .version());
    }


    /**
     * DD-Q1 (a), review M2 negative control: the version sniff never declares or expands a DTD
     * entity — neither from an external DTD (a readable {@code file:} URI) nor from an internal
     * subset. Built from the 2.1 fixture, whose namespace alone yields 2.1: a sniff that loaded or
     * expanded the entity reference <code>&amp;v;</code> would read
     * {@code def:DefineVersion="2.0.0"} and answer 2.0.
     */
    @Test
    void theVersionSniffNeverExpandsADtdEntity(@TempDir Path aDir) throws IOException
    {
        Path dtd = Files.writeString(aDir.resolve("define.dtd"), "<!ENTITY v \"2.0.0\">\n",
                StandardCharsets.UTF_8);
        String entityRef = fixtureText("xsd-clean-21.xml").replace("def:DefineVersion=\"2.1.0\"",
                "def:DefineVersion=\"&v;\"");
        assertTrue(entityRef.contains("&v;"), "the fixture must carry def:DefineVersion");
        assertNotEquals(DefineXmlConverter.Version.V2_0,
                DefinePrePass.run(
                        withDoctype(entityRef, "<!DOCTYPE ODM SYSTEM \"" + dtd.toUri() + "\">"))
                        .version(),
                "external DTD");
        assertNotEquals(DefineXmlConverter.Version.V2_0, DefinePrePass
                .run(withDoctype(entityRef, "<!DOCTYPE ODM [<!ENTITY v \"2.0.0\">]>")).version(),
                "internal subset");
    }


    @Test
    void clean20DocumentValidatesAgainst20Schema()
    {
        DefinePrePass.Result result = run("xsd-clean-20.xml");
        assertEquals(DefineXmlConverter.Version.V2_0, result.version());
        assertEquals(List.of(), result.findings());
    }


    /**
     * The repo's pilot fixture carries {@code def:Class} as an ItemGroupDef <em>attribute</em> (the
     * 2.0 style); Define-XML 2.1 makes it a child element, so the vendored 2.1 schema flags exactly
     * that one attribute. Documented expectation, not a fixture defect to fix here.
     */
    @Test
    void pilotCleanFixtureHasTheKnownDefClassSchemaFinding()
    {
        DefinePrePass.Result result = run("pilot-clean-21.xml");
        assertEquals(DefineXmlConverter.Version.V2_1, result.version());
        ConformanceFinding finding = sole(result);
        assertEquals("PMDA-DD0004", finding.getRuleId());
        assertTrue(finding.getMessage().contains("def:Class"), finding.getMessage());
    }


    @Test
    void missingRequiredAttributeMapsToDd0003()
    {
        ConformanceFinding finding = sole(run("xsd-missing-required-attribute-21.xml"));
        assertEquals("PMDA-DD0003", finding.getRuleId());
        assertEquals(Category.XSD, finding.getCategory());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertEquals(26, finding.getLine());
        assertNotNull(finding.getColumn());
        assertNull(finding.getElement());
        assertDetail(finding, "cvc-complex-type.4", "Mandatory", "ItemRef");
    }


    @Test
    void undeclaredAttributeMapsToDd0004()
    {
        ConformanceFinding finding = sole(run("xsd-undeclared-attribute-21.xml"));
        assertEquals("PMDA-DD0004", finding.getRuleId());
        assertEquals(Category.XSD, finding.getCategory());
        assertEquals(Severity.WARNING, finding.getSeverity());
        assertNotNull(finding.getLine());
        assertTrue(finding.getMessage().contains("cvc-complex-type.3.2"), finding.getMessage());
    }


    /**
     * Xerces reports mis-ordered and unknown elements through the identical
     * {@code cvc-complex-type.2.4.a} message, so wrong order maps to DD0007 (whose sheet MESSAGE is
     * that Xerces text verbatim); DD0008 is not distinguishable from the SAX stream.
     */
    @Test
    void wrongElementOrderMapsToDd0007()
    {
        ConformanceFinding finding = sole(run("xsd-wrong-element-order-21.xml"));
        assertEquals("PMDA-DD0007", finding.getRuleId());
        assertEquals(Severity.WARNING, finding.getSeverity());
        assertTrue(finding.getMessage().contains("Invalid content was found starting with element"),
                finding.getMessage());
    }


    @Test
    void incompleteElementContentMapsToDd0006()
    {
        ConformanceFinding finding = sole(run("xsd-incomplete-content-21.xml"));
        assertEquals("PMDA-DD0006", finding.getRuleId());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertDetail(finding, "cvc-complex-type.2.4.b", "GlobalVariables");
    }


    @Test
    void missingXmlDeclarationMapsToOd0010()
    {
        ConformanceFinding finding = sole(run("xsd-no-xml-declaration-21.xml"));
        assertEquals("PMDA-OD0010", finding.getRuleId());
        assertEquals(Category.of("PMDA"), finding.getCategory());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertNull(finding.getLine());
    }


    @Test
    void missingDefNamespaceReportsDd0002AlongsideSchemaFindings()
    {
        DefinePrePass.Result result = run("xsd-missing-def-namespace-21.xml");
        assertEquals(DefineXmlConverter.Version.V2_1, result.version());
        List<ConformanceFinding> dd0002 = result.findings().stream()
                .filter(finding -> finding.getRuleId().equals("PMDA-DD0002")).toList();
        assertEquals(1, dd0002.size(), () -> "findings: " + result.findings());
        assertEquals(Category.of("PMDA"), dd0002.get(0).getCategory());
        assertEquals(Severity.REJECT, dd0002.get(0).getSeverity());
        assertEquals("ODM", dd0002.get(0).getElement());
        assertTrue(dd0002.get(0).getMessage().contains("http://www.cdisc.org/ns/def/v2.1"),
                dd0002.get(0).getMessage());
        // pinned schema noise on this fixture: def:Context + def:DefineVersion missing (DD0003
        // twice) and the unprefixed DefineVersion not allowed (DD0004)
        assertEquals(2, result.findings().stream()
                .filter(finding -> finding.getRuleId().equals("PMDA-DD0003")).count());
        assertEquals(1, result.findings().stream()
                .filter(finding -> finding.getRuleId().equals("PMDA-DD0004")).count());
        assertEquals(4, result.findings().size());
    }


    @Test
    void notWellFormedDocumentMapsToOd0001AndHasNoVersion()
    {
        DefinePrePass.Result result = run("xsd-not-well-formed-21.xml");
        assertNull(result.version());
        ConformanceFinding finding = sole(result);
        assertEquals("PMDA-OD0001", finding.getRuleId());
        assertEquals(Category.XSD, finding.getCategory());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertEquals(10, finding.getLine());
        // A well-formedness error carries no cvc key. "</Study>" (the expected end tag) appears
        // verbatim in this message in all 11 JDK locales; a bare "Study" would also match
        // StudyName, StudyDescription, ...
        assertDetail(finding, "</Study>");
    }


    @Test
    void wrongRootElementMapsToOd0012()
    {
        ConformanceFinding finding = sole(run("xsd-wrong-root-21.xml"));
        assertEquals("PMDA-OD0012", finding.getRuleId());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertDetail(finding, "cvc-elt.1", "NotODM");
    }


    /** Xerces double-reports one bad value; the classifier dedupes to a single finding. */
    @Test
    void invalidIntegerValueMapsToDeduplicatedOd0013()
    {
        ConformanceFinding finding = sole(run("xsd-invalid-integer-21.xml"));
        assertEquals("PMDA-OD0013", finding.getRuleId());
        assertEquals(Severity.WARNING, finding.getSeverity());
        assertEquals(26, finding.getLine());
        assertDetail(finding, "cvc-attribute.3", "OrderNumber");
    }


    @Test
    void invalidDatetimeValueMapsToDeduplicatedOd0017()
    {
        ConformanceFinding finding = sole(run("xsd-invalid-datetime-21.xml"));
        assertEquals("PMDA-OD0017", finding.getRuleId());
        assertEquals(Severity.WARNING, finding.getSeverity());
        assertDetail(finding, "cvc-attribute.3", "CreationDateTime");
    }


    /** An enum violation matches no mapped key and lands on the sheet's DD0001 catch-all. */
    @Test
    void unmappedSchemaErrorFallsBackToDd0001CatchAll()
    {
        ConformanceFinding finding = sole(run("xsd-invalid-enum-value-21.xml"));
        assertEquals("PMDA-DD0001", finding.getRuleId());
        assertEquals(Category.XSD, finding.getCategory());
        assertEquals(Severity.REJECT, finding.getSeverity());
        assertDetail(finding, "cvc-attribute.3", "FileType");
    }

}
