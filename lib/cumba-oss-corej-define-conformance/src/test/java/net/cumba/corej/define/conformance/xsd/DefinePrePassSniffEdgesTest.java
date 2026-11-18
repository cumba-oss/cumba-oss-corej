package net.cumba.corej.define.conformance.xsd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.xml.sax.helpers.DefaultHandler;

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

    /**
     * A bare {@code <!DOCTYPE ODM>}: no external id, no internal subset, well-formed. The two sniff
     * tests below use it.
     */
    private static final byte[] BARE_DOCTYPE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE ODM>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"/>
            """.getBytes(StandardCharsets.UTF_8);

    /**
     * The premise of {@link #aBareDoctypeHasNoVersionNeverAFailure}, measured on the sniff's own
     * factory: the JDK parser, told to ignore the DOCTYPE, fails UNCHECKED on a bare
     * {@code <!DOCTYPE ODM>} (JDK 25: a {@link NullPointerException} inside Xerces, its DTD grammar
     * bucket having no active grammar). If a JDK fixes that, this test reds and the sniff's
     * {@link RuntimeException} arm becomes a guard on a defect that no longer occurs: re-measure
     * and decide, do not delete the arm silently.
     */
    @Test
    void theJdkSniffParserFailsUncheckedOnABareDoctype() throws Exception
    {
        DocumentBuilder builder = DefinePrePass.versionSniffFactory().newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        assertThrows(RuntimeException.class,
                () -> builder.parse(new ByteArrayInputStream(BARE_DOCTYPE)));
    }


    /**
     * A bare {@code <!DOCTYPE ODM>} is refused by the hardened DOM parse like any DOCTYPE, and the
     * DOCTYPE-ignoring sniff then fails inside the JDK parser
     * ({@link #theJdkSniffParserFailsUncheckedOnABareDoctype}): that is no detected version, never
     * a failure of the pre-pass, and the cause goes to the class's logger at DEBUG (JUL
     * {@code FINE}), naming the JDK's exception. Red before the fix: the
     * {@link NullPointerException} escaped {@link DefinePrePass#run}, so the engine failed on a
     * well-formed define.
     */
    @Test
    void aBareDoctypeHasNoVersionNeverAFailure()
    {
        List<LogRecord> records = new ArrayList<>();
        DefinePrePass.Result result = logged(records, () -> DefinePrePass.run(BARE_DOCTYPE));
        assertNull(result.version());
        assertEquals(1, records.size(), records::toString);
        LogRecord record = records.get(0);
        assertEquals(Level.FINE, record.getLevel());
        assertTrue(record.getMessage().startsWith("The Define-XML version sniff failed inside the"
                + " JDK parser; no version detected"), record.getMessage());
        assertInstanceOf(RuntimeException.class, record.getThrown());
    }


    /**
     * Runs {@code aRun} with {@link DefinePrePass}'s logger at {@code FINE}, collecting its
     * records.
     */
    private static <T> T logged(List<LogRecord> aRecords, Supplier<T> aRun)
    {
        Logger logger = Logger.getLogger(DefinePrePass.class.getName());
        Level savedLevel = logger.getLevel();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord aRecord)
            {
                aRecords.add(aRecord);
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        logger.setLevel(Level.FINE);
        logger.addHandler(handler);
        try
        {
            return aRun.get();
        }
        finally
        {
            logger.removeHandler(handler);
            logger.setLevel(savedLevel);
        }
    }

}
