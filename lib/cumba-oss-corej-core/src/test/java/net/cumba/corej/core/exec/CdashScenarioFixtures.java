package net.cumba.corej.core.exec;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredScenario;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} — a synthetic CDASHIG 2.3 store in the stored shape of
 * the real one (store export, P0 item 3), carrying the scenario shapes the plan's rows name:
 * <ul>
 * <li>VS with a domain-level field table and the <i>HorizontalGeneric</i> scenario, whose
 * distinguishing set is {@code VSGRPID} plus three template fields, one of them {@code HR};</li>
 * <li>EG with no field table: <i>Central Reading</i> (empty distinguishing set), <i>Local
 * Reading</i>, <i>Central Reading with Investigator Assessment</i> (EGAENO, EGEVAL, EGMHNO,
 * {@code INTP_EGORRES}, all optional);</li>
 * <li>LB with no field table: <i>Central Processing</i> and <i>Central Processing with CS</i> (both
 * empty sets) and <i>Local Processing</i>; the Central field {@code LBFAST} binds the {@code NY}
 * codelist (C-code only, as 2.1 / 2.2 publish) — a codelist that exists only on a scenario
 * field;</li>
 * <li>DM with no field table and its two birth-date scenarios.</li>
 * </ul>
 */
final class CdashScenarioFixtures
{

    static final String HG = "VS - Implementation Options: HorizontalGeneric";

    static final String EG_CENTRAL = "Central Reading";

    static final String EG_LOCAL = "Local Reading";

    static final String EG_INV = "Central Reading with Investigator Assessment";

    static final String LB_CENTRAL = "Central Processing";

    static final String LB_CENTRAL_CS = "Central Processing with CS";

    static final String LB_LOCAL = "Local Processing";

    static final String DM_THREE = "Birth date collection using three date fields";

    static final String DM_SINGLE = "Birth date collection using a single date field";

    private CdashScenarioFixtures()
    {
    }


    /** A store holding the fixture product (plus the populated SDTM fixtures and their CT). */
    static StoreMetadataProviderFactory factory(Path aDir) throws IOException
    {
        Path file = aDir.resolve("cdash-scenarios-store.zip");
        MetadataStoreFixtures.populatedWriter().addProduct(product()).write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    /** The CDASHIG 2.3 provider over {@link #factory}, the SDTM CT bound. */
    static MetadataProvider provider(StoreMetadataProviderFactory aFactory)
    {
        return aFactory
                .forCdash("cdashig", "2-3", List.of(), List.of(MetadataStoreFixtures.PKG_SDTM_1))
                .orElseThrow();
    }


    static StoredProduct product()
    {
        StoredDomain vs = new StoredDomain("VS", "Vital Signs", "1", null,
                List.of(f("STUDYID", "1", "HR"), f("VSTEST", "2", "HR"), f("VSORRES", "3", "HR"),
                        f("VSPOS", "4", "O")));
        StoredScenario hg = new StoredScenario(HG, "Vital Signs", "VS", "1",
                List.of(f("STUDYID", "1", "HR"), f("VSGRPID", "2", "O"),
                        f("[VSTESTCD]_VSORRES", "3", "HR"), f("[VSTESTCD]_VSDAT", "4", "R/C"),
                        f("[VSTESTCD]_VSPOS", "5", "O")));
        StoredDomain eg = new StoredDomain("EG", "ECG", "2", null, List.of());
        StoredScenario egCentral = new StoredScenario(EG_CENTRAL, "ECG", "EG", "1",
                List.of(f("STUDYID", "1", "HR"), f("EGTESTCD", "2", "HR")));
        StoredScenario egLocal = new StoredScenario(EG_LOCAL, "ECG", "EG", "2",
                List.of(f("STUDYID", "1", "HR"), f("EGTESTCD", "2", "HR"), f("EGTEST", "3", "HR"),
                        f("EGORRES", "4", "HR")));
        StoredScenario egInv = new StoredScenario(EG_INV, "ECG Test Results", "EG", "3",
                List.of(f("STUDYID", "1", "HR"), f("EGTESTCD", "2", "HR"), f("EGEVAL", "3", "O"),
                        f("INTP_EGORRES", "4", "O"), f("EGMHNO", "5", "O"), f("EGAENO", "6", "O")));
        StoredDomain lb = new StoredDomain("LB", "Laboratory Test Results", "3", null, List.of());
        StoredField lbfast = StoredField.builder().name("LBFAST").label("Fasting Status")
                .ordinal("3").core("O").simpleDatatype("Char").codelistIds(List.of("C66742"))
                .build();
        StoredScenario lbCentral = new StoredScenario(LB_CENTRAL, "Labs", "LB", "1",
                List.of(f("STUDYID", "1", "HR"), f("LBREFID", "2", "HR"), lbfast));
        StoredScenario lbCentralCs = new StoredScenario(LB_CENTRAL_CS, "Labs", "LB", "2",
                List.of(f("STUDYID", "1", "HR"), f("LBREFID", "2", "HR"), lbfast,
                        f("LBCLSIG", "4", "R/C")));
        StoredScenario lbLocal = new StoredScenario(LB_LOCAL, "Labs", "LB", "3",
                List.of(f("STUDYID", "1", "HR"), f("LBREFID", "2", "HR"), lbfast,
                        f("LBCLSIG", "4", "R/C"), f("LBNAM", "5", "R/C"),
                        f("LBORNRLO", "6", "R/C")));
        StoredDomain dm = new StoredDomain("DM", "Demographics", "4", null, List.of());
        StoredScenario dmThree = new StoredScenario(DM_THREE, "Demographics", "DM", "1",
                List.of(f("STUDYID", "1", "HR"), f("BRTHYY", "2", "R/C"), f("BRTHMO", "3", "R/C"),
                        f("BRTHDD", "4", "R/C")));
        StoredScenario dmSingle = new StoredScenario(DM_SINGLE, "Demographic", "DM", "2",
                List.of(f("STUDYID", "1", "HR"), f("BRTHDAT", "2", "R/C")));
        return StoredProduct.builder().key("standards/cdashig/2-3").name("CDASHIG v2.3")
                .label("Clinical Data Acquisition Standards Harmonization Implementation Guide")
                .version("2-3").modelHref("/mdr/cdash/1-3")
                .classes(List.of(
                        new StoredClass("Findings", "Findings", "3", List.of(), List.of(), null,
                                List.of(vs, eg, lb),
                                List.of(hg, egCentral, egLocal, egInv, lbCentral, lbCentralCs,
                                        lbLocal),
                                List.of()),
                        new StoredClass("Special-Purpose", "Special-Purpose", "5", List.of(),
                                List.of(), null, List.of(dm), List.of(dmThree, dmSingle),
                                List.of())))
                .build();
    }


    private static StoredField f(String aName, String aOrdinal, String aCore)
    {
        return StoredField.builder().name(aName).label(aName + " label").ordinal(aOrdinal)
                .core(aCore).simpleDatatype("Char").build();
    }
}
