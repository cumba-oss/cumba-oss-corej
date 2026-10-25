package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.provider.csv.CsvProviderSupplier;
import net.cumba.datatable.provider.csv.CsvTableProvider;
import net.cumba.datatable.provider.dsj.DsjProviderSupplier;
import net.cumba.datatable.provider.dsj.DsjTableProvider;
import net.cumba.datatable.provider.sas.xpt.XptProviderSupplier;
import net.cumba.datatable.provider.sas.xpt.XptTableProvider;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-meddra-code-term-pairs}: a MedDRA code column is often NUMERIC in real data — the
 * CDISC pilot's {@code ae.xpt} carries {@code AEPTCD} as a SAS numeric, a Dataset-JSON file as an
 * {@code integer}, a CSV loads it as a number — while the house file keys {@code decodes.PTCD} by
 * the code's text. The pair reads the code cell's text ({@code getValueAsString}): an integral
 * numeric must read as {@code 10000001}, never {@code 10000001.0} or {@code 1.0000001E7}, or every
 * valid row would fire. Each table is loaded by the REAL provider (a hand-built table would only
 * assert the fixture's own value type); row 1 is a PT code with its PT name, row 2 the code with
 * another PT's name (the control that the rule reads the column at all).
 */
class MedDraCodeTermPairProvidersTest
{

    @TempDir
    private Path tmp;

    @Test
    void aNumericPtCodeFromAnXptFilePairs() throws IOException
    {
        Path xpt = tmp.resolve("ae.xpt");
        Files.write(xpt, xpt());
        IDataTable ae = new XptTableProvider().provide(xpt.toUri(), XptProviderSupplier.FI_XPT);
        assertFiresOnlyTheMismatch(ae);
    }


    @Test
    void anIntegerPtCodeFromADatasetJsonFilePairs() throws IOException
    {
        Path json = tmp.resolve("ae.json");
        Files.writeString(json, """
                {"datasetJSONCreationDateTime": "2024-01-01T00:00:00",
                 "datasetJSONVersion": "1.1.0", "itemGroupOID": "IG.AE", "records": 2,
                 "name": "AE", "label": "Adverse Events",
                 "columns": [
                   {"itemOID": "IT.AE.USUBJID", "name": "USUBJID", "label": "Subject",
                    "dataType": "string", "length": 8},
                   {"itemOID": "IT.AE.AEPTCD", "name": "AEPTCD", "label": "Preferred Term Code",
                    "dataType": "integer"},
                   {"itemOID": "IT.AE.AEDECOD", "name": "AEDECOD",
                    "label": "Dictionary-Derived Term", "dataType": "string", "length": 20}],
                 "rows": [["1", 10000001, "Alpha"], ["2", 10000002, "Alpha"]]}
                """, StandardCharsets.UTF_8);
        IDataTable ae = new DsjTableProvider().provide(json.toUri(),
                DsjProviderSupplier.FI_DSJ_JSON);
        assertFiresOnlyTheMismatch(ae);
    }


    @Test
    void aNumericPtCodeFromACsvFilePairs() throws IOException
    {
        Path csv = tmp.resolve("ae.csv");
        Files.writeString(csv, "USUBJID,AEPTCD,AEDECOD\n1,10000001,Alpha\n2,10000002,Alpha\n",
                StandardCharsets.UTF_8);
        IDataTable ae = new CsvTableProvider().provide(csv.toUri(), CsvProviderSupplier.FI_CSV);
        assertFiresOnlyTheMismatch(ae);
    }


    private void assertFiresOnlyTheMismatch(IDataTable aTable) throws IOException
    {
        DataValueType type = aTable.getMetaData().getColumn(aTable.getColumnIndex("AEPTCD"))
                .getType();
        assertTrue(Set.of(DataValueType.DOUBLE, DataValueType.LONG).contains(type),
                "the provider loads AEPTCD as a number: " + type);
        assertEquals(2L, aTable.getRowCount());
        RuntimeDictionaryProvider dicts = MedDraMiniDistribution.install(tmp.resolve("d"),
                MedDraMiniDistribution.convert(tmp.resolve("raw")));
        assertEquals(List.of(2L), MedDraCodeTermPairTest
                .fired(MedDraCodeTermPairTest.binding("AEPTCD, AEDECOD"), aTable, dicts));
    }

    // ------------------------------------------------------------------ a SAS v5 transport file

    private static final int RECORD = 80;

    private static final String HEADER = "HEADER RECORD*******";

    private static final String STAMP = "01JAN24:00:00:00";

    /**
     * A two-row {@code AE} member in SAS transport v5 (TS-140): {@code USUBJID} $8, {@code AEPTCD}
     * numeric (8-byte IBM float), {@code AEDECOD} $20. Built byte by byte so the internal and OSS
     * twins share it (no XPT writer is on either test path).
     */
    private static byte[] xpt()
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        record(out, HEADER + "LIBRARY HEADER RECORD!!!!!!!000000000000000000000000000000  ");
        record(out, "SAS     SAS     SASLIB  9.4     X64_10PR" + " ".repeat(24) + STAMP);
        record(out, STAMP);
        record(out, HEADER + "MEMBER  HEADER RECORD!!!!!!!000000000000000001600000000140  ");
        record(out, HEADER + "DSCRPTR HEADER RECORD!!!!!!!000000000000000000000000000000  ");
        record(out,
                "SAS     " + pad("AE", 8) + "SASDATA 9.4     X64_10PR" + " ".repeat(24) + STAMP);
        record(out, STAMP + " ".repeat(16) + pad("Adverse Events", 40) + pad("", 8));
        record(out, HEADER + "NAMESTR HEADER RECORD!!!!!!!000000000300000000000000000000  ");
        ByteArrayOutputStream namestrs = new ByteArrayOutputStream();
        namestr(namestrs, 2, 8, 1, "USUBJID", "Subject", 0);
        namestr(namestrs, 1, 8, 2, "AEPTCD", "Preferred Term Code", 8);
        namestr(namestrs, 2, 20, 3, "AEDECOD", "Dictionary-Derived Term", 16);
        padded(out, namestrs.toByteArray());
        record(out, HEADER + "OBS     HEADER RECORD!!!!!!!000000000000000000000000000000  ");
        ByteArrayOutputStream rows = new ByteArrayOutputStream();
        row(rows, "1", 10_000_001L, "Alpha");
        row(rows, "2", 10_000_002L, "Alpha");
        padded(out, rows.toByteArray());
        return out.toByteArray();
    }


    private static void row(ByteArrayOutputStream aOut, String aSubject, long aCode, String aTerm)
    {
        aOut.writeBytes(pad(aSubject, 8).getBytes(StandardCharsets.US_ASCII));
        aOut.writeBytes(ibm(aCode));
        aOut.writeBytes(pad(aTerm, 20).getBytes(StandardCharsets.US_ASCII));
    }


    /** The 140-byte NAMESTR record of one variable. */
    private static void namestr(ByteArrayOutputStream aOut, int aType, int aLength, int aNumber,
            String aName, String aLabel, int aPosition)
    {
        ByteBuffer b = ByteBuffer.allocate(140);
        b.putShort((short) aType).putShort((short) 0).putShort((short) aLength)
                .putShort((short) aNumber);
        b.put(pad(aName, 8).getBytes(StandardCharsets.US_ASCII));
        b.put(pad(aLabel, 40).getBytes(StandardCharsets.US_ASCII));
        b.put(pad("", 8).getBytes(StandardCharsets.US_ASCII));
        b.putShort((short) 0).putShort((short) 0).putShort((short) 0);
        b.put(pad("", 2).getBytes(StandardCharsets.US_ASCII));
        b.put(pad("", 8).getBytes(StandardCharsets.US_ASCII));
        b.putShort((short) 0).putShort((short) 0);
        b.putInt(aPosition);
        aOut.writeBytes(b.array());
    }


    /**
     * A positive integer below 2^56 as an IBM System/360 double: base-16 exponent biased by 64, a
     * 56-bit fraction normalised so its leading hex digit is non-zero.
     */
    private static byte[] ibm(long aValue)
    {
        long fraction = aValue;
        int exponent = 64 + 14;
        while ((fraction & 0x00F0_0000_0000_0000L) == 0)
        {
            fraction <<= 4;
            exponent--;
        }
        ByteBuffer b = ByteBuffer.allocate(8);
        b.putLong(((long) exponent << 56) | fraction);
        return b.array();
    }


    private static void record(ByteArrayOutputStream aOut, String aText)
    {
        aOut.writeBytes(pad(aText, RECORD).getBytes(StandardCharsets.US_ASCII));
    }


    private static void padded(ByteArrayOutputStream aOut, byte[] aBytes)
    {
        aOut.writeBytes(aBytes);
        int rest = aBytes.length % RECORD;
        if (rest != 0)
        {
            aOut.writeBytes(" ".repeat(RECORD - rest).getBytes(StandardCharsets.US_ASCII));
        }
    }


    private static String pad(String aText, int aWidth)
    {
        return aText + " ".repeat(aWidth - aText.length());
    }
}
