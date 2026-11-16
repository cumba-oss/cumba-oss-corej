package net.cumba.corej.define.conformance.xsd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;

/**
 * The version sniff of {@link DefinePrePass} (the DOCTYPE-ignoring second parse) beyond what
 * {@link DefinePrePassTest} covers: the hardening its javadoc promises is really on the factory,
 * and a document the sniff cannot parse either is dropped quietly instead of being printed to the
 * console.
 */
class DefinePrePassSniffEdgesTest
{

    /**
     * The sniff factory is "strictly LESS exposed" than the schema validator's parser: no external
     * DTD and no external schema may be fetched (both access lists empty, not the JDK default
     * {@code all}), secure processing on, XInclude off, namespace-aware, the DOCTYPE skipped.
     */
    @Test
    void theSniffFactoryCarriesEveryPromisedHardeningSetting() throws Exception
    {
        DocumentBuilderFactory factory = DefinePrePass.versionSniffFactory();
        assertEquals("", factory.getAttribute(XMLConstants.ACCESS_EXTERNAL_DTD));
        assertEquals("", factory.getAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA));
        assertTrue(factory.getFeature(XMLConstants.FEATURE_SECURE_PROCESSING));
        assertFalse(factory.isXIncludeAware());
        assertTrue(factory.isNamespaceAware());
        assertEquals("ignore", factory.getAttribute("jdk.xml.dtd.support"));
    }


    /**
     * A DOCTYPE document the sniff cannot parse either (an entity the skipped DOCTYPE would have
     * declared) has no detected version, and the sniff's own parse failure is not printed: the JDK
     * parser writes an unhandled fatal error to {@code System.err} unless an error handler is set.
     * The DOM parse of the same bytes may report its DOCTYPE refusal (line 2); nothing may report
     * the entity on line 4, which only the DOCTYPE-ignoring sniff ever reaches.
     */
    // the saved System.err is the JVM's own stream, restored, never closed here
    @SuppressWarnings("PMD.CloseResource")
    @Test
    void anUnparseableSniffIsDroppedWithoutConsoleNoise()
    {
        byte[] bytes = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE ODM [ ]>
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3">
                <Study>&v;</Study>
                </ODM>
                """.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.err;
        DefinePrePass.Result result;
        try (PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8))
        {
            System.setErr(sink);
            result = DefinePrePass.run(bytes);
        }
        finally
        {
            System.setErr(original);
        }
        assertNull(result.version());
        List<String> entityLineReports = captured.toString(StandardCharsets.UTF_8).lines()
                .filter(l -> l.contains(":4:")).toList();
        assertEquals(List.of(), entityLineReports, captured.toString(StandardCharsets.UTF_8));
    }

}
