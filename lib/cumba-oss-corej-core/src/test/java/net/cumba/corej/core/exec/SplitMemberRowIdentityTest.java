package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-split-member-row-identity} SRI-T1, through {@link RuleRunner#execute} — the
 * engine entry point the product and the scenario harness call — so the finding's sequence is
 * observed where a report reads it ({@link Violation#getSeq()}), not on a helper.
 *
 * <p>
 * Before the fix the engine looked the sequence up as {@code <table name>SEQ}: on a split member
 * ({@code QSCG} with {@code DOMAIN = QS}) and on an Associated Persons data set ({@code APMH},
 * which SDTMIG-AP 1.0 gives {@code MHSEQ}) that column does not exist, so the finding carried no
 * sequence, while {@code OutputVariableDeriver} keeps {@code --SEQ} out of the finding's values
 * because the identity carries it — the sequence was in neither channel. SDTMIG <i>Splitting
 * Domains</i> rule 2: <i>"All variables that require a domain prefix (e.g., --TESTCD, --LOC) must
 * use the value of DOMAIN as the prefix value"</i>.
 * </p>
 */
class SplitMemberRowIdentityTest
{

    /** Fires on every row, so every row's identity is observed. */
    private static Rule everyRow() throws java.io.IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"COREJ-XX0064":{"Core":{"Id":"COREJ-XX0064","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Check":{"expression":"not empty(USUBJID)"},
                "Outcome":{"Message":"probe"}}}}
                """).getRules().get("COREJ-XX0064");
        assertNotNull(rule);
        return rule;
    }


    private static List<String> seqs(IDataTable aTable, String aDomainCode)
        throws java.io.IOException
    {
        RuleExecutionResult r = RuleRunner.execute(everyRow(), aTable, _ -> null, aDomainCode, null,
                null, null, Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(),
                EngineLimits.DEFAULT_SEVERITY_THRESHOLD);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        return r.getViolations().stream().map(v -> String.valueOf(v.getSeq())).toList();
    }


    @Test
    void aFindingOnASplitMemberCarriesTheRowsDashDashSeq() throws java.io.IOException
    {
        IDataTable qscg = MockTable.of().name("QSCG").col("STUDYID", "S1", "S1")
                .col("DOMAIN", "QS", "QS").col("USUBJID", "S1-01", "S1-02").col("QSSEQ", "7", "8")
                .build();
        // red before the fix: [null, null] (QSCGSEQ looked up)
        assertEquals(List.of("7", "8"), seqs(qscg, "QS"));
    }


    @Test
    void aFindingOnAnAssociatedPersonsDataSetCarriesItsParentSequence() throws java.io.IOException
    {
        // SDTMIG-AP 1.0: APMH carries MHSEQ, never APMHSEQ
        IDataTable apmh = MockTable.of().name("APMH").col("STUDYID", "S1").col("DOMAIN", "APMH")
                .col("APID", "AP-1").col("USUBJID", "S1-01").col("MHSEQ", "3")
                .col("MHTERM", "ASTHMA").build();
        // red before the fix: [null]
        assertEquals(List.of("3"), seqs(apmh, "APMH"));
    }


    @Test
    void theRunsDashDashSeqWinsOverTheNameSequence() throws java.io.IOException
    {
        IDataTable both = MockTable.of().name("QSCG").col("DOMAIN", "QS").col("USUBJID", "S1-01")
                .col("QSCGSEQ", "99").col("QSSEQ", "5").build();
        // red before the fix: [99]
        assertEquals(List.of("5"), seqs(both, "QS"));
    }


    @Test
    void aDataSetWhoseDomainCellDisagreesKeepsItsNameSequence() throws java.io.IOException
    {
        // SRI-D1's fallback (section 9 call 1): no VSSEQ, the name's LBSEQ stays the identity
        IDataTable lb = MockTable.of().name("LB").col("DOMAIN", "VS").col("USUBJID", "S1-01")
                .col("LBSEQ", "4").build();
        assertEquals(List.of("4"), seqs(lb, "VS"));
    }


    @Test
    void anAdamRecordKeepsItsAseqBesideAnSdtmTraceabilityCopy() throws java.io.IOException
    {
        // RV-P64 M1: ADAE with DOMAIN = AE carries AESEQ (traceability) and ASEQ (its own); the
        // prefix step must not read AESEQ
        IDataTable adae = MockTable.of().name("ADAE").col("DOMAIN", "AE").col("USUBJID", "S1-01")
                .col("AESEQ", "11").col("ASEQ", "1").build();
        assertEquals(List.of("1"), seqs(adae, "AE"));
    }


    @Test
    void theUnchangedShapesKeepTheirIdentity() throws java.io.IOException
    {
        IDataTable ae = MockTable.of().name("AE").col("DOMAIN", "AE").col("USUBJID", "S1-01")
                .col("AESEQ", "2").build();
        assertEquals(List.of("2"), seqs(ae, "AE"));
        IDataTable dm = MockTable.of().name("DM").col("DOMAIN", "DM").col("USUBJID", "S1-01")
                .build();
        assertEquals(List.of("null"), seqs(dm, "DM"));
        IDataTable supp = MockTable.of().name("SUPPAE").col("RDOMAIN", "AE").col("USUBJID", "S1-01")
                .col("QNAM", "X").build();
        assertEquals(List.of("null"), seqs(supp, "SUPPAE"));
    }
}
