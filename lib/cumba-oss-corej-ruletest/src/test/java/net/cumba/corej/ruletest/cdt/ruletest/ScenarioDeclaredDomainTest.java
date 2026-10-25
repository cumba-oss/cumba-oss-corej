package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-engine-leftovers} EB2 (EB-Q2 (c)) in the {@code .cdt} harness: a scenario's
 * {@code #define-xml} declares the domain of a zero-row split member exactly as the production
 * resolver does, and a decorating resolver passes the declaration through.
 */
class ScenarioDeclaredDomainTest
{

    private static final String PACKAGE = """
            {"rules":{"CDISC-XX0002":{"Core":{"Id":"CDISC-XX0002","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Dataset",
            "Scope":{"Domains":{"Include":["AE"]}},
            "Check":{"expression":"not ds_exists(\\"FA\\")"},
            "Outcome":{"Message":"FA is missing"}}}}
            """;

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.EB2H"
                 CreationDateTime="2026-10-25T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="EB2" DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.FACE" Name="FACE" Domain="FA" Repeating="Yes"
                                Purpose="Tabulation" SASDatasetName="FACE">
                    <ItemRef ItemOID="IT.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.STUDYID" Name="STUDYID" DataType="text" Length="20"/>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static final String DATA = """
            dataset AE label="Adverse Events"
            col STUDYID type=Char
            col USUBJID type=Char
            ---
            S1 | 01
            ---
            dataset FACE label="Findings About - CE"
            col STUDYID type=Char
            col DOMAIN type=Char
            ---
            ---
            """;

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static Rule rule() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("CDISC-XX0002");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    @Test
    void theScenariosDefineDeclaresAZeroRowMembersDomain(@TempDir Path aDir) throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), DEFINE, StandardCharsets.UTF_8);
        RunEnvironment env = new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir));
        Path file = aDir.resolve("s.cdt");
        ScenarioRunResult declared = ScenarioRunner.runText(rule(),
                "#!RuleTest\n#test CDISC-XX0002 expect=noViolation domain=AE\n"
                        + "#define-xml define.xml\n" + DATA,
                file, env, null);
        assertEquals(Outcome.PASS, declared.outcome(),
                "FACE (zero rows) is FA by the Define: " + declared.detail());
        ScenarioRunResult undeclared = ScenarioRunner.runText(rule(),
                "#!RuleTest\n#test CDISC-XX0002 expect=violation domain=AE\n" + DATA, file, env,
                null);
        assertEquals(Outcome.PASS, undeclared.outcome(),
                "no Define: FA stays absent (no name guessing): " + undeclared.detail());
    }


    @Test
    void theOverridingResolverDelegatesTheDeclaration()
    {
        DatasetResolver.WithInventory base = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String aName)
            {
                return null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return Set.of("FACE");
            }


            @Override
            public @Nullable String declaredDomainOf(String aMemberName)
            {
                return "FACE".equals(aMemberName) ? "FA" : null;
            }
        };
        OverridingResolver over = OverridingResolver.overrides(base, Map.of());
        assertEquals("FA", over.declaredDomainOf("FACE"));
        assertNull(over.declaredDomainOf("LB"));
    }
}
