package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;
import net.cumba.cdisc.define.NamespaceAgnosticAttrFactory;
import net.cumba.cdisc.metadata.store.CtSelection;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReportMember;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PLAN-bugfix-define-xml-xxe red 11: a Define-XML carrying a {@code DOCTYPE} with an external
 * {@code file:} entity, handed to an engine run as its {@code defineXmlPath}. Before the fix the
 * entity was expanded into the parsed model (the local file's content became the study name) and
 * the define counted as parsed. Now the parser refuses it: the run reports the define unusable as
 * for any unparseable define (one {@code CUMBA-DEFINE-PARSE} ERROR, the WARN names the refusal),
 * the CT binding reads it as declaring nothing, and the file's content is in no finding, no
 * conformance detail and no log record.
 */
class StudyValidationServiceDoctypeDefineTest
{

    /** {@code ValidationReportBuilder.DEFINE_PARSE_ERROR_RULE_ID}, spelled out: the stable id. */
    private static final String DEFINE_PARSE = "CUMBA-DEFINE-PARSE";

    @TempDir
    Path tempDir;

    private String marker;

    private Path define;


    @BeforeEach
    void setUp() throws IOException
    {
        marker = "SECRET-" + UUID.randomUUID();
        Path secret = Files.writeString(tempDir.resolve("secret.txt"), marker,
                StandardCharsets.UTF_8);
        // A Define-XML 2.1 that declares one CT package, its study name the external entity.
        define = Files.writeString(tempDir.resolve("define.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE ODM [<!ENTITY x SYSTEM "%s">]>
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1" FileOID="x" FileType="Snapshot"
                     ODMVersion="1.3.2" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="ST">
                    <GlobalVariables><StudyName>&x;</StudyName>
                      <StudyDescription>d</StudyDescription>
                      <ProtocolName>p</ProtocolName></GlobalVariables>
                    <MetaDataVersion OID="MDV" Name="m" def:DefineVersion="2.1.0">
                      <def:Standards>
                        <def:Standard OID="STD.CT1" Name="CDISC/NCI" Type="CT"
                            PublishingSet="SDTM" Version="2024-03-29" Status="Final"/>
                      </def:Standards>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """.formatted(secret.toUri()), StandardCharsets.UTF_8);
    }


    private static IDataTable dmTable()
    {
        return MockTable.of().name("DM").label("Demographics")
                .col("USUBJID", "SUBJ-001", "SUBJ-002").build();
    }


    private static IMetadataLibrary studyMeta()
    {
        return TestMetadataFixtures.lib("study").meta(MetadataKeys.STANDARD_NAME, "custom")
                .meta(MetadataKeys.STANDARD_VERSION, "1-0")
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("USUBJID", 0, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
    }


    private Path writeRule() throws IOException
    {
        Path dir = Files.createDirectory(tempDir.resolve("rules"));
        String fileName = "rules-custom-1-0.json";
        Files.writeString(dir.resolve(fileName), """
                {"rules": {"u1": {"id": "u1", "Core": {"Id": "CORE-X-911"},
                  "Scope": {"Domains": {"Include": ["ALL"]}},
                  "Check": {"expression": "not empty(USUBJID)"}}}}
                """);
        new net.cumba.corej.core.RulePackageManifest("test",
                List.of(new net.cumba.corej.core.RulePackageManifest.Entry(fileName, "CDISC",
                        "custom", "1-0", 1, List.of()))).writeTo(dir);
        return dir;
    }


    /**
     * Every record of the root logger while open (the engine logs through {@code System.Logger},
     * whose default backend is java.util.logging). Inline, so the OSS twin ports it unchanged.
     */
    private static final class RootCapture extends Handler implements AutoCloseable
    {

        private final List<LogRecord> records = Collections.synchronizedList(new ArrayList<>());

        RootCapture()
        {
            setLevel(Level.ALL);
            Logger.getLogger("").addHandler(this);
        }


        List<LogRecord> records()
        {
            return records;
        }


        @Override
        public void publish(LogRecord aRecord)
        {
            records.add(aRecord);
        }


        @Override
        public void flush()
        {
            // nothing buffered
        }


        @Override
        public void close()
        {
            Logger.getLogger("").removeHandler(this);
        }
    }


    /** A log record as a handler would print it: message, parameters, thrown. */
    private static String render(LogRecord aRecord)
    {
        return new SimpleFormatter().format(aRecord);
    }


    private void assertNoMarkerIn(List<LogRecord> aRecords)
    {
        for (LogRecord r : aRecords)
        {
            assertFalse(render(r).contains(marker), "the file's content was logged: " + render(r));
        }
    }


    private static boolean aWarningNamesTheRefusal(List<LogRecord> aRecords)
    {
        return aRecords.stream().anyMatch(r -> r.getLevel() == Level.WARNING
                && render(r).contains(NamespaceAgnosticAttrFactory.DOCTYPE_REFUSED));
    }


    @Test
    void red11_theRunReportsTheDefineUnusableAndLeaksNothing() throws IOException
    {
        StudyValidationResult result;
        List<LogRecord> records;
        try (RootCapture log = new RootCapture())
        {
            result = new StudyValidationService("0.0.0-test").validate(StudyValidationParams
                    .builder().manager(CountingStudyManager.create(dmTable(), studyMeta()))
                    .dataLibrary(tempDir.toString()).rulesDir(writeRule().toString())
                    .rulesPackages(List.of("custom-1-0"))
                    .metadataProducts(List.of("standards/custom/1-0"))
                    .defineXmlPath(define.toString()).build());
            records = new ArrayList<>(log.records());
        }
        List<ValidationFinding> parseErrors = new ArrayList<>();
        for (ValidationReportMember m : result.report().getMembers())
        {
            for (ValidationFinding f : m.getFindings())
            {
                assertFalse(String.valueOf(f.getMessage()).contains(marker),
                        "the file's content reached a finding: " + f.getMessage());
                if (DEFINE_PARSE.equals(f.getRuleId()))
                {
                    parseErrors.add(f);
                }
            }
        }
        assertEquals(1, parseErrors.size(), "the define is reported unusable, once");
        assertFalse(String.valueOf(result.sections().conformanceDetails()).contains(marker),
                "the file's content reached the conformance details");
        assertTrue(aWarningNamesTheRefusal(records), "no WARNING names the DOCTYPE refusal");
        assertNoMarkerIn(records);
    }


    @Test
    void red11_theCtBindingReadsTheDefineAsDeclaringNothing()
    {
        CtSelection selection;
        List<LogRecord> records;
        try (RootCapture log = new RootCapture();
                DefineStoreBinding binding = DefineStoreBinding.resolve(define, List.of(), null))
        {
            selection = binding.selection();
            records = new ArrayList<>(log.records());
        }
        assertEquals(CtSelection.Source.NONE, selection.source(), selection.toString());
        assertEquals(List.of(), selection.packageIds());
        assertTrue(aWarningNamesTheRefusal(records), "no WARNING names the DOCTYPE refusal");
        assertNoMarkerIn(records);
    }
}
