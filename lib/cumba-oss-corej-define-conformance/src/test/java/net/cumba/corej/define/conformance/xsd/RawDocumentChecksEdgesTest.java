package net.cumba.corej.define.conformance.xsd;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import org.junit.jupiter.api.Test;

/** The raw prolog reads: where the declaration ends, a bare declaration, the encoding finding. */
class RawDocumentChecksEdgesTest
{

    /** The encoding is read from the declaration only, never from what follows it. */
    @Test
    void theEncodingIsReadFromTheDeclarationAlone()
    {
        assertNull(RawDocumentChecks.declaredEncoding(
                "<?xml version=\"1.0\"?><!-- encoding=\"EBCDIC\" --><ODM/>".getBytes(UTF_8)));
        assertEquals("UTF-8", RawDocumentChecks.declaredEncoding(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><!-- encoding=\"EBCDIC\" --><ODM/>"
                        .getBytes(UTF_8)));
        // a declaration not closed within the prolog window is read as far as it goes
        assertEquals("UTF-8", RawDocumentChecks.declaredEncoding(
                ("<?xml version=\"1.0\" encoding=\"UTF-8\"" + " ".repeat(250)).getBytes(UTF_8)));
    }


    @Test
    void aFileThatIsExactlyTheDeclarationOpenerStartsWithIt()
    {
        assertTrue(RawDocumentChecks.startsWithXmlDeclaration("<?xml".getBytes(US_ASCII)));
    }


    @Test
    void thePrePassReportsADisallowedEncoding()
    {
        byte[] doc = """
                <?xml version="1.0" encoding="US-ASCII"?>
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1"/>
                """.getBytes(US_ASCII);
        List<String> ids = DefinePrePass.run(doc).findings().stream()
                .map(ConformanceFinding::getRuleId).toList();
        assertTrue(ids.contains("PMDA-OD0011"), ids.toString());
    }
}
