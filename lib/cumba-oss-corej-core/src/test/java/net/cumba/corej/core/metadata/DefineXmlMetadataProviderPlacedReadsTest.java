package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.corej.core.exec.CdashPlacement;
import net.cumba.corej.core.exec.CdashScenarioRoster;
import net.cumba.corej.core.exec.LibraryRead;
import net.cumba.corej.core.exec.LibraryUnavailableCause;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.gen.DefineXMLProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link DefineXmlMetadataProvider}'s placed (DS-D14) reads and the capability reads the forwarding
 * test leaves open: the ODM's declaration wins or overlays where the class says so, everything else
 * is the fallback's placed answer, and without a fallback the "cannot answer" default. The fallback
 * answers each placed read differently from its unplaced twin, so a forward of the wrong overload
 * is seen too.
 */
class DefineXmlMetadataProviderPlacedReadsTest
{

    private static final CdashPlacement DM = CdashPlacement.undeclared("DM");

    static final CdashScenarioRoster ROSTER = CdashScenarioRoster.of("CDASHIG 2-3", List.of());

    /**
     * An ODM declaring one DM variable (DOMAIN, role Identifier) and, for dataset {@code DM},
     * domain {@code aDeclaredDomain}.
     */
    private static DefineXMLProvider odm(@Nullable String aDeclaredDomain)
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of();
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                return "DM".equals(datasetName)
                        ? List.of(Map.of("name", "DOMAIN", "role", "Identifier"))
                        : List.of();
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of("DM");
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }


            @Override
            public @Nullable String getDeclaredDomain(String datasetName)
            {
                return "DM".equals(datasetName) ? aDeclaredDomain : null;
            }
        };
    }

    /** A library fallback answering the placed reads with a "placed" tag, the rest plainly. */
    static final class Fallback implements MetadataProvider, LibraryUnavailableCause
    {

        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of("UNPLACED_ORDER");
        }


        @Override
        public List<String> getColumnOrder(String domain, CdashPlacement placement)
        {
            return List.of("PLACED_ORDER_" + domain + "_" + placement.domain());
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of("source", "unplaced");
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable,
                CdashPlacement placement)
        {
            return Map.of("source", "placed", "role", "STALE", "length", "8", "variable", variable);
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public @Nullable String getStandard()
        {
            return "SDTMIG";
        }


        @Override
        public @Nullable String getVersion()
        {
            return "3.4";
        }


        @Override
        public List<String> getColumnOrderOfCores(String domain, Set<String> cores)
        {
            return List.of("UNPLACED_CORES_" + domain + "_" + cores.size());
        }


        @Override
        public List<String> getColumnOrderOfCores(String domain, Set<String> cores,
                CdashPlacement placement)
        {
            return List.of("PLACED_CORES_" + domain + "_" + cores.size());
        }


        @Override
        public @Nullable String libraryReadRefusal(LibraryRead read, String domain)
        {
            return "unplaced refusal " + read + " " + domain;
        }


        @Override
        public @Nullable String libraryReadRefusal(LibraryRead read, String domain,
                CdashPlacement placement)
        {
            return "placed refusal " + read + " " + domain;
        }


        @Override
        public CdashScenarioRoster cdashScenarioRoster()
        {
            return ROSTER;
        }


        @Override
        public @Nullable String getDeclaredDatasetDomain(String datasetName)
        {
            return "FALLBACK_" + datasetName;
        }


        @Override
        public String libraryUnavailableCause()
        {
            return "the store holds no SDTMIG 3.4";
        }
    }

    private static DefineXmlMetadataProvider wrapped()
    {
        return new DefineXmlMetadataProvider(odm("DM"), new Fallback());
    }


    private static DefineXmlMetadataProvider defineOnly()
    {
        return new DefineXmlMetadataProvider(odm("DM"), null);
    }


    /**
     * The placed variable read: a declared variable is the fallback's placed map overlaid by the
     * ODM's declaration; an undeclared one is the fallback's placed map as is.
     */
    @Test
    void placedVariableReadOverlaysTheOdmOnTheFallbacksPlacedAnswer()
    {
        Map<String, String> declared = wrapped().getVariableMetadata("DM", "DOMAIN", DM);
        assertEquals("placed", declared.get("source"));
        assertEquals("8", declared.get("length"), "the fallback's keys survive the overlay");
        assertEquals("Identifier", declared.get("role"), "the ODM's role wins");
        assertEquals("DOMAIN", declared.get("name"));
        assertEquals("[]", declared.get("codelist_coded_codes"));

        assertEquals(new Fallback().getVariableMetadata("DM", "STUDYID", DM),
                wrapped().getVariableMetadata("DM", "STUDYID", DM));
    }


    /**
     * Without a fallback the placed variable read is the ODM's declaration alone, and empty for an
     * undeclared variable.
     */
    @Test
    void placedVariableReadWithoutFallbackIsTheOdmsAlone()
    {
        assertEquals(defineOnly().getVariableMetadata("DM", "DOMAIN"),
                defineOnly().getVariableMetadata("DM", "DOMAIN", DM));
        assertEquals("Identifier",
                defineOnly().getVariableMetadata("DM", "DOMAIN", DM).get("role"));
        assertEquals(Map.of(), defineOnly().getVariableMetadata("DM", "STUDYID", DM));
    }


    /**
     * The placed column order: the ODM's declared order when it declares one, else the fallback's
     * placed order, else empty.
     */
    @Test
    void placedColumnOrderIsTheDeclaredElseTheFallbacksPlaced()
    {
        assertEquals(List.of("DOMAIN"), wrapped().getColumnOrder("DM", DM));
        assertEquals(List.of("DOMAIN"), defineOnly().getColumnOrder("DM", DM));
        assertEquals(List.of("PLACED_ORDER_AE_DM"), wrapped().getColumnOrder("AE", DM));
        assertEquals(List.of(), defineOnly().getColumnOrder("AE", DM));
    }


    /** CE-Q1: fields by core are the fallback's, placed and unplaced, and empty without one. */
    @Test
    void fieldsByCoreAreTheFallbacksOnly()
    {
        Set<String> cores = Set.of("Req", "Exp");
        assertEquals(List.of("UNPLACED_CORES_DM_2"), wrapped().getColumnOrderOfCores("DM", cores));
        assertEquals(List.of("PLACED_CORES_DM_2"),
                wrapped().getColumnOrderOfCores("DM", cores, DM));
        assertEquals(List.of(), defineOnly().getColumnOrderOfCores("DM", cores));
        assertEquals(List.of(), defineOnly().getColumnOrderOfCores("DM", cores, DM));
    }


    /** C-8b / DS-D14: both refusals are the fallback's, and none without a fallback. */
    @Test
    void libraryReadRefusalsAreTheFallbacks()
    {
        assertEquals("unplaced refusal MODEL DM",
                wrapped().libraryReadRefusal(LibraryRead.MODEL, "DM"));
        assertEquals("placed refusal MODEL DM",
                wrapped().libraryReadRefusal(LibraryRead.MODEL, "DM", DM));
        assertNull(defineOnly().libraryReadRefusal(LibraryRead.MODEL, "DM"));
        assertNull(defineOnly().libraryReadRefusal(LibraryRead.MODEL, "DM", DM));
    }


    /** DS-D3: the roster is the fallback's, and {@link CdashScenarioRoster#NONE} without one. */
    @Test
    void scenarioRosterIsTheFallbacksElseNone()
    {
        assertSame(ROSTER, wrapped().cdashScenarioRoster());
        assertSame(CdashScenarioRoster.NONE, defineOnly().cdashScenarioRoster());
    }


    /**
     * EB2: the ODM's declared domain wins; the fallback is asked only when the ODM declares
     * nothing; with neither, {@code null}.
     */
    @Test
    void declaredDatasetDomainIsTheOdmsElseTheFallbacks()
    {
        assertEquals("DM", wrapped().getDeclaredDatasetDomain("DM"));
        assertEquals("FALLBACK_AE", wrapped().getDeclaredDatasetDomain("AE"));
        assertEquals("DM", defineOnly().getDeclaredDatasetDomain("DM"));
        assertNull(defineOnly().getDeclaredDatasetDomain("AE"));
        assertEquals("FALLBACK_DM", new DefineXmlMetadataProvider(odm(null), new Fallback())
                .getDeclaredDatasetDomain("DM"));
    }


    /** CE-D1 / TX-D5: the cause and the version are the fallback's, {@code null} without one. */
    @Test
    void unavailableCauseAndVersionAreTheFallbacks()
    {
        assertEquals("the store holds no SDTMIG 3.4", wrapped().libraryUnavailableCause());
        assertNull(defineOnly().libraryUnavailableCause());
        assertEquals("3.4", wrapped().getVersion());
        assertNull(defineOnly().getVersion());
    }
}
