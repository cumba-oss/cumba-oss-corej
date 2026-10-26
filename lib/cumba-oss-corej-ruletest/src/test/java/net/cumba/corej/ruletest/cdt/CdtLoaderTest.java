package net.cumba.corej.ruletest.cdt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Stream;
import net.cumba.corej.ruletest.cdt.CdtLoader.CdtParseException;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.impl.support.OverlayDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Unit tests for {@link CdtLoader}.
 */
class CdtLoaderTest
{

    /**
     * ⭐ The SAS special missings must survive into the table as MISSING on <b>every</b> column type
     * — review H1/H2, 2026-09-17.
     *
     * <p>
     * This branch is otherwise <b>untested by construction</b>: zero {@code .cdt} fixtures in
     * either this repository or the rules repository author a special-missing sentinel, so the
     * whole corpus gate is green whether the code works or not. That is exactly how H1 reached a
     * committed state through three green gates.
     * </p>
     *
     * <p>
     * ⛔ The CHAR assertion is the load-bearing one, and since PLAN-cdt-char-missing-contract phase
     * 6 it is <b>also this repo's guard on the fix</b>. The loader no longer wraps a special
     * missing itself: the cell goes through the ordinary {@code setValue}, and the overlay wraps
     * the raw enum with {@code DataValueSupport.getAsDataValue(val, STRING)}. That helper used to
     * resolve its type switch first, so the STRING arm returned {@code new DataValueString(".A")} —
     * ordinary data, {@code isMissingOrInvalid()} false; it now resolves
     * {@code instanceof MissingValue} above the switch. ⛔ The local workaround in {@code CdtLoader}
     * was removed ON PURPOSE so that this assertion reds if the hoist is ever reverted — with the
     * workaround in place it stayed green either way. Measured 2026-09-18: against a pre-hoist
     * datatable this assertion fails, against the fixed one it passes.
     * </p>
     *
     * <p>
     * Assert the {@code IDataValue} view, not {@code getValue()}: the engine reads cells through
     * the former, and only the former was wrong.
     * </p>
     */
    @Test
    void specialMissingsSurviveAsMissingOnBothCharAndNumericColumns()
    {
        String content = """
                dataset T
                col C type=Char
                col N type=Num
                ---
                .A | .B
                .  | .
                x  | 1
                ---
                """;
        OverlayDataTable t = CdtLoader.parse(content, "test");

        // Row 0 — the flavours must survive, and must READ AS MISSING through IDataValue.
        assertTrue(t.getDataValue(0, 0).isMissingOrInvalid(), "a .A CHAR cell must be missing");
        assertTrue(t.getDataValue(0, 1).isMissingOrInvalid(), "a .B NUM cell must be missing");
        assertEquals(MissingValue.MIS_A, t.getValue(0, 0), "and it must keep its FLAVOUR");
        assertEquals(MissingValue.MIS_B, t.getValue(0, 1));

        // Row 1 — plain `.` stays filtered, so an unset cell still answers missing. This is the
        // half that protects the 313 blank numeric cells' hashCodeAt.
        assertTrue(t.getDataValue(1, 0).isMissingOrInvalid());
        assertTrue(t.getDataValue(1, 1).isMissingOrInvalid());

        // Row 2 — ordinary data is untouched, and `.A` must not be confused with the string ".A".
        assertEquals("x", t.getValue(2, 0));
        assertFalse(t.getDataValue(2, 0).isMissingOrInvalid());
    }


    @Test
    void parse_minimal_charColumns()
    {
        String content = """
                dataset ADLBC
                col USUBJID
                col PARAMCD
                ---
                01-001 | ALB
                01-002 | GLUC
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        DataTableMeta meta = table.getMetaData();
        assertEquals("ADLBC", meta.getName());
        assertEquals(2, table.getRowCount());
        assertEquals(2, meta.getColumnCount());
        assertEquals("USUBJID", meta.getColumn(0).getName());
        assertEquals(DataValueType.STRING, meta.getColumn(0).getType());
        assertEquals("01-001", table.getValue(0, 0));
        assertEquals("ALB", table.getValue(0, 1));
        assertEquals("01-002", table.getValue(1, 0));
        assertEquals("GLUC", table.getValue(1, 1));
    }


    @Test
    void parse_numericColumn_parsesDouble()
    {
        String content = """
                dataset ADLBC
                col USUBJID type=Char
                col AVAL    type=Num
                ---
                01-001 | 3.5
                01-002 | 95.2
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals(DataValueType.DOUBLE, table.getMetaData().getColumn(1).getType());
        assertEquals(3.5, (double) table.getValue(0, 1), 0.0001);
        assertEquals(95.2, (double) table.getValue(1, 1), 0.0001);
    }


    @Test
    void parse_nullValues_emptyField_and_dot()
    {
        String content = """
                dataset ADLBC
                col USUBJID type=Char
                col PARAMCD type=Char
                col AVAL    type=Num
                ---
                01-001 |      | 3.5
                01-002 | GLUC | .
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        // Empty char field → "" (NOT null).
        //
        // ⚠ This assertion was assertNull in the coreJ monorepo. It changed with the dependency,
        // not with this loader: the monorepo's own CdtValues.missingFor(CHAR) answered null, while
        // net.cumba.datatable.provider.cdt's answers "" — its javadoc states the project-wide
        // contract, that a character column has no missing sentinel because the empty string IS
        // its missing value, the same spelling the CSV / SAS7BDAT / XPT / DSJ providers already
        // use. Against the full stack the .cdt harness now agrees with every other provider
        // instead of being the one that yields null.
        assertEquals("", table.getValue(0, 1));
        // Dot in numeric field → null. Unchanged: a numeric column has no null spelling
        // (DataBufferDouble rejects it), so parseValue answers MissingValue.MIS, CdtLoader leaves
        // the cell unset, and an unset cell reads back null.
        assertNull(table.getValue(1, 2));
        // Other values present
        assertEquals("01-001", table.getValue(0, 0));
        assertEquals("GLUC", table.getValue(1, 1));
    }


    @Test
    void parse_quotedLabel_withSpaces()
    {
        String content = """
                dataset ADLBC label="Lab Chemistry"
                col USUBJID type=Char label="Unique Subject Identifier"
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals("Lab Chemistry", table.getMetaData().getLabel());
        assertEquals("Unique Subject Identifier", table.getMetaData().getColumn(0).getLabel());
    }


    @Test
    void parse_classShortcut_expanded()
    {
        String content = """
                dataset ADLBC class=BDS
                col USUBJID
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        Object classVal = table.getMetaData().getMetaData("dataset_class");
        assertEquals("BASIC DATA STRUCTURE", classVal);
    }


    /**
     * The {@code uri=} dataset attribute becomes the table's source URI — the input
     * {@code extract_metadata("dataset_location")} reads — and is ALSO kept in the table-metadata
     * map so the attribute survives a CdtWriter round-trip.
     */
    @Test
    void parse_uriAttribute_setsTableUriAndKeepsMetadataKey()
    {
        String content = """
                dataset BW uri=file:///study/send/BW.xpt
                col USUBJID
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals(java.net.URI.create("file:///study/send/BW.xpt"),
                table.getMetaData().getTableURI());
        assertEquals("file:///study/send/BW.xpt", table.getMetaData().getMetaData("uri"));
    }


    /** No {@code uri=} means no URI: the accessor must see null, not a fabricated location. */
    @Test
    void parse_withoutUriAttribute_leavesTableUriNull()
    {
        String content = """
                dataset BW
                col USUBJID
                ---
                01-001
                """;
        assertNull(CdtLoader.parse(content, "test").getMetaData().getTableURI());
    }


    /** A malformed URI is an authoring error naming the dataset, never a silently dropped attr. */
    @Test
    void parse_malformedUri_isRejected()
    {
        String content = """
                dataset BW uri="file:// bad uri"
                col USUBJID
                ---
                01-001
                """;
        CdtParseException ex = assertThrows(CdtParseException.class,
                () -> CdtLoader.parse(content, "test"));
        assertTrue(ex.getMessage().contains("dataset BW"), ex.getMessage());
        assertTrue(ex.getMessage().contains("invalid uri="), ex.getMessage());
    }


    @Test
    void parse_classFullName_passthrough()
    {
        String content = """
                dataset ADAE class="OCCURRENCE DATA STRUCTURE"
                col USUBJID
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals("OCCURRENCE DATA STRUCTURE", table.getMetaData().getMetaData("dataset_class"));
    }


    @Test
    void parse_dateColumn_isoStringToSasDays()
    {
        // 2020-01-01 is 21915 days after SAS epoch 1960-01-01
        String content = """
                dataset ADLBC
                col ASTDT type=Date
                ---
                2020-01-01
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        double value = (double) table.getValue(0, 0);
        assertEquals(21915.0, value, 0.0001);
        // Auto-derived format
        assertEquals("DATE9.", table.getMetaData().getColumn(0).getDisplayFormat());
    }


    @Test
    void parse_timeColumn_isoStringToSeconds()
    {
        String content = """
                dataset ADLBC
                col ASTTM type=Time
                ---
                14:30:00
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        double value = (double) table.getValue(0, 0);
        assertEquals(14 * 3600 + 30 * 60, value, 0.0001);
        assertEquals("TIME5.", table.getMetaData().getColumn(0).getDisplayFormat());
    }


    @Test
    void parse_datetimeColumn_isoStringToSasSeconds()
    {
        // 2020-01-01T00:00:00 = 21915 days * 86400 sec
        String content = """
                dataset ADLBC
                col ASTDTM type=DateTime
                ---
                2020-01-01T00:00:00
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        double value = (double) table.getValue(0, 0);
        assertEquals(21915.0 * 86400, value, 0.0001);
        assertEquals("DATETIME20.", table.getMetaData().getColumn(0).getDisplayFormat());
    }


    @Test
    void parse_explicitFormat_overridesAutoDerivation()
    {
        String content = """
                dataset ADLBC
                col ASTDT type=Date format=YYMMDD10.
                ---
                2020-01-01
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals("YYMMDD10.", table.getMetaData().getColumn(0).getDisplayFormat());
    }


    @Test
    void parse_lengthAttribute()
    {
        String content = """
                dataset ADLBC
                col USUBJID type=Char length=20
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals(20, table.getMetaData().getColumn(0).getLength());
    }


    @Test
    void parse_codelistAttribute_storedAsMetadata()
    {
        String content = """
                dataset ADSL
                col RACE type=Char codelist=C74457
                ---
                WHITE
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals("C74457", table.getMetaData().getMetaData("RACE.codelist"));
    }


    @Test
    void parse_comments_and_blankLines_ignored()
    {
        String content = """
                # This is a comment
                # Another comment
                dataset ADLBC

                # Comment between dataset and columns
                col USUBJID type=Char

                col PARAMCD type=Char
                # Comment before separator
                ---
                # Comment in data section
                01-001 | ALB

                01-002 | GLUC
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals(2, table.getRowCount());
    }


    @Test
    void parse_unknownAttribute_silentlyIgnored()
    {
        String content = """
                dataset ADLBC version=1.3
                col USUBJID type=Char origin=Assigned mandatory=true
                ---
                01-001
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        // Parses without error. Unknown dataset attrs stored as table metadata.
        assertNotNull(table.getMetaData());
        assertEquals("01-001", table.getValue(0, 0));
    }


    @Test
    void parse_missingSeparator_throwsError()
    {
        String content = """
                dataset ADLBC
                col USUBJID
                01-001
                """;
        CdtParseException ex = assertThrows(CdtParseException.class,
                () -> CdtLoader.parse(content, "test"));
        // The provider parser reports the expected-col-or-fence error; look for either
        // substring. The original wording included "---" but the refactor in commit
        // 7cd8995d switched to "fence line".
        assertTrue(ex.getMessage().contains("fence") || ex.getMessage().contains("expected 'col"),
                "unexpected error message: " + ex.getMessage());
    }


    private static Stream<Arguments> parseErrorScenarios()
    {
        return Stream.of(Arguments.of("missingDatasetLine", """
                col USUBJID
                ---
                01-001
                """, "expected 'dataset'"), Arguments.of("wrongFieldCount", """
                dataset ADLBC
                col USUBJID type=Char
                col PARAMCD type=Char
                ---
                01-001
                """, "1 field"), Arguments.of("invalidNumericValue", """
                dataset ADLBC
                col AVAL type=Num
                ---
                not-a-number
                """, "invalid NUM"), Arguments.of("unknownType", """
                dataset ADLBC
                col USUBJID type=Boolean
                ---
                true
                """, "unknown column type"), Arguments.of("unterminatedQuote", """
                dataset ADLBC label="Unterminated
                col USUBJID
                ---
                01-001
                """, "unterminated quoted string"));
    }


    @ParameterizedTest(name = "parse_{0}_throwsError")
    @MethodSource("parseErrorScenarios")
    void parse_throwsError(String aScenario, String aContent, String aExpectedSubstring)
    {
        CdtParseException ex = assertThrows(CdtParseException.class,
                () -> CdtLoader.parse(aContent, "test"));
        assertTrue(ex.getMessage().contains(aExpectedSubstring),
                "scenario=" + aScenario + " message=" + ex.getMessage());
    }


    @Test
    void parse_realisticCdiscAd0117_invalid()
    {
        // Real-world example: uniqueness violation within PARAMCD
        String content = """
                # CDISC-AD0117 invalid: same ATPTN=1 maps to two different ATPTs within HEIGHT
                dataset ADLBC class=BDS label="Lab Chemistry"
                col PARAMCD type=Char label="Parameter Code"
                col ATPTN   type=Char label="Planned Time Point Number"
                col ATPT    type=Char label="Planned Time Point Name"
                ---
                HEIGHT | 1 | Baseline
                HEIGHT | 1 | Different Label
                HEIGHT | 2 | Week 2
                """;
        OverlayDataTable table = CdtLoader.parse(content, "test");
        assertEquals("ADLBC", table.getMetaData().getName());
        assertEquals("Lab Chemistry", table.getMetaData().getLabel());
        assertEquals(3, table.getRowCount());
        assertEquals("BASIC DATA STRUCTURE", table.getMetaData().getMetaData("dataset_class"));
        assertEquals("HEIGHT", table.getValue(0, 0));
        assertEquals("1", table.getValue(0, 1));
        assertEquals("Baseline", table.getValue(0, 2));
        assertEquals("Different Label", table.getValue(1, 2));
    }

    // ---- the decode charset (PLAN-provider-encoding-metadata, E7) -------------------------


    private static OverlayDataTable withHeader(String aHeader)
    {
        return CdtLoader.parse(aHeader + "\ncol USUBJID type=Char\n---\nA\n---\n", "test");
    }


    @Test
    void parse_undeclaredEncoding_isTheFormatsUtf8()
    {
        OverlayDataTable t = withHeader("dataset DM");
        assertEquals("UTF-8", t.getMetaData().getMetaData("Encoding"));
        assertEquals("FORMAT", t.getMetaData().getMetaData("EncodingSource"));
    }


    @Test
    void parse_declaredEncoding_winsAndDefaultsToDeclared()
    {
        // How a scenario simulates a latin1 XPT for extract_metadata("encoding").
        OverlayDataTable t = withHeader("dataset DM Encoding=ISO-8859-1");
        assertEquals("ISO-8859-1", t.getMetaData().getMetaData("Encoding"));
        assertEquals("DECLARED", t.getMetaData().getMetaData("EncodingSource"));
    }


    @Test
    void parse_declaredEncodingAndSource_bothKept()
    {
        OverlayDataTable t = withHeader("dataset DM Encoding=ISO-8859-1 EncodingSource=CONFIGURED");
        assertEquals("ISO-8859-1", t.getMetaData().getMetaData("Encoding"));
        assertEquals("CONFIGURED", t.getMetaData().getMetaData("EncodingSource"));
    }


    @Test
    void parse_loneDeclaredSource_isDropped()
    {
        OverlayDataTable t = withHeader("dataset DM EncodingSource=DEFAULT");
        assertEquals("UTF-8", t.getMetaData().getMetaData("Encoding"));
        assertEquals("FORMAT", t.getMetaData().getMetaData("EncodingSource"));
    }

    // ---- CJ-2 ruletest: the classpath entry ----------------------------------------------------

    private static final String SQ_FAMILY = "net/cumba/corej/ruletest/scope_fixtures/sq-family.cdt";

    @Test
    void loadResourceReadsTheFirstDatasetOfAClasspathFile() throws java.io.IOException
    {
        OverlayDataTable t = CdtLoader.loadResource(SQ_FAMILY);
        assertEquals("SQLB", t.getMetaData().getName());
        assertEquals("Associated Persons Supplemental Qualifiers for LB",
                t.getMetaData().getLabel());
    }


    @Test
    void loadResourceFallsBackToItsOwnLoaderWithoutAContextLoader() throws java.io.IOException
    {
        Thread thread = Thread.currentThread();
        ClassLoader context = thread.getContextClassLoader();
        thread.setContextClassLoader(null);
        try
        {
            assertEquals("SQLB", CdtLoader.loadResource(SQ_FAMILY).getMetaData().getName());
        }
        finally
        {
            thread.setContextClassLoader(context);
        }
    }


    @Test
    void aMissingResourceIsNamed()
    {
        java.io.IOException e = assertThrows(java.io.IOException.class,
                () -> CdtLoader.loadResource("no/such/fixture.cdt"));
        assertEquals("CDT resource not found on classpath: no/such/fixture.cdt", e.getMessage());
    }


    @Test
    void theSubclassAttributeIsStoredExpanded()
    {
        OverlayDataTable t = CdtLoader.parse("""
                dataset ADTTE subclass=TTE
                col USUBJID type=Char
                ---
                01
                """, "s.cdt");
        assertEquals("TIME-TO-EVENT", t.getMetaData().getMetaData("dataset_subclass"));
        OverlayDataTable verbatim = CdtLoader.parse("""
                dataset ADTTE subclass="SOMETHING ELSE"
                col USUBJID type=Char
                ---
                01
                """, "s.cdt");
        assertEquals("SOMETHING ELSE", verbatim.getMetaData().getMetaData("dataset_subclass"));
    }


    /**
     * G-300's note: the {@code structure=} attribute expands the medical-device structures too, as
     * the dataset line's class shortcuts always did. Red-first: at {@code ad2ddcaf}
     * {@code MD-OCCDS} was stored verbatim (a bogus token the detector then ignored).
     */
    @Test
    void theStructureAttributeExpandsTheMedicalDeviceShortcuts()
    {
        for (String[] pair : new String[][]
        {
                {
                        "MD-OCCDS", "MEDICAL DEVICE OCCURRENCE DATA STRUCTURE"
                },
                {
                        "MD-BDS", "MEDICAL DEVICE BASIC DATA STRUCTURE"
                },
                {
                        "OCCDS", "OCCURRENCE DATA STRUCTURE"
                }
        })
        {
            OverlayDataTable t = CdtLoader.parse(
                    "dataset ADDE structure=" + pair[0] + "\ncol USUBJID type=Char\n---\n01\n",
                    "s.cdt");
            assertEquals(pair[1], t.getMetaData().getMetaData("dataset_structure"), pair[0]);
        }
    }
}
