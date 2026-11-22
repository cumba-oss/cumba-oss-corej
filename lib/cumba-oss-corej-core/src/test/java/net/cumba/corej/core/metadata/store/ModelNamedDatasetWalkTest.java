package net.cumba.corej.core.metadata.store;

import static net.cumba.corej.core.metadata.CustomDomainWalkFixture.dataset;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-gap-model-column-order-supp-relrec} MCO-T4, through the real store-backed
 * provider: the model walk ({@code get_model_column_order}) of a SUPP-- data set is the bound
 * Model's own SUPPQUAL dataset (EG-CG-S5-1: SDTM 2.0 lists {@code APID}, {@code POOLID},
 * {@code SPDEVID}, the IG's SUPPQUAL does not), and a data set the Model names is walked as itself
 * whatever its {@code DOMAIN} cell says (EG-CG-S5-2: a RELREC with {@code DOMAIN=X} walked as a
 * domain {@code X} answered nothing, so every model-walk rule SKIPPED it).
 */
class ModelNamedDatasetWalkTest
{

    private static final DatasetResolver NO_RESOLVER = _ -> null;

    private static final List<String> MODEL_SUPPQUAL = List.of("STUDYID", "RDOMAIN", "USUBJID",
            "APID", "POOLID", "SPDEVID", "IDVAR", "IDVARVAL", "QNAM", "QVAL");

    private static final List<String> MODEL_RELREC = List.of("STUDYID", "RDOMAIN", "USUBJID",
            "APID", "POOLID", "SPDEVID", "IDVAR", "IDVARVAL", "RELTYPE", "RELID");

    @TempDir
    private Path temp;

    private MetadataProvider provider;

    @BeforeEach
    void openStore() throws IOException
    {
        Path file = temp.resolve("store.zip");
        new MetadataStoreWriter().addProduct(ig()).addProduct(model())
                .publishedCtPackages(List.of()).productCatalogue(List.of()).write(file);
        provider = StoreMetadataProviderFactory.open(file).forSdtm("sdtmig", "3-4", List.of())
                .orElseThrow();
    }


    @Test
    void aSupplementWalksTheModelsSuppQual()
    {
        IDataTable suppdm = dataset("SUPPDM", null, "STUDYID", "RDOMAIN", "USUBJID", "POOLID",
                "QNAM", "QVAL");
        assertEquals(MODEL_SUPPQUAL, provider.getStandardModelVariables(suppdm, NO_RESOLVER));
    }


    @Test
    void aSupplementWithADomainCellStillWalksTheModelsSuppQual()
    {
        IDataTable suppae = dataset("SUPPAE", "AE", "STUDYID", "RDOMAIN", "USUBJID", "QNAM",
                "QVAL");
        assertEquals(MODEL_SUPPQUAL, provider.getStandardModelVariables(suppae, NO_RESOLVER));
    }


    @Test
    void aRelrecWithADomainCellWalksTheModelsRelrec()
    {
        for (String cell : List.of("X", "AE"))
        {
            IDataTable relrec = dataset("RELREC", cell, "STUDYID", "RDOMAIN", "USUBJID", "IDVAR",
                    "IDVARVAL", "RELTYPE", "RELID");
            assertEquals(MODEL_RELREC, provider.getStandardModelVariables(relrec, NO_RESOLVER),
                    "DOMAIN=" + cell);
        }
    }


    @Test
    void aDomainKeepsItsCell()
    {
        IDataTable aehe = dataset("AEHE", "AE", "STUDYID", "USUBJID", "AESEQ", "AETERM");
        assertEquals(List.of("STUDYID", "DOMAIN", "USUBJID", "AESEQ", "AETERM"),
                provider.getStandardModelVariables(aehe, NO_RESOLVER), "a split walks its domain");
    }


    private static StoredVariable variable(String aName, String aOrdinal, String aRole)
    {
        return StoredVariable.builder().name(aName).label(aName + " label").ordinal(aOrdinal)
                .role(aRole).simpleDatatype("Char").build();
    }


    private static StoredDataset ds(String aName, String... aVariables)
    {
        StoredVariable[] vars = new StoredVariable[aVariables.length];
        for (int i = 0; i < aVariables.length; i++)
        {
            vars[i] = variable(aVariables[i], Integer.toString(i + 1), "Identifier");
        }
        return new StoredDataset(aName, aName + " label", "1", null, List.of(vars), null, null);
    }


    private static StoredClass klass(String aName, List<StoredVariable> aClassVariables,
            StoredDataset... aDatasets)
    {
        return new StoredClass(aName, aName, "1", aClassVariables, List.of(aDatasets), null,
                List.of(), List.of(), List.of());
    }


    private static StoredProduct ig()
    {
        return StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG v3.4")
                .version("3.4").modelHref("/mdr/sdtm/2-0")
                .classes(List.of(
                        klass("Events", List.of(),
                                ds("AE", "STUDYID", "DOMAIN", "USUBJID", "AESEQ", "AETERM")),
                        klass("Relationship", List.of(),
                                ds("SUPPQUAL", "STUDYID", "RDOMAIN", "USUBJID", "IDVAR", "IDVARVAL",
                                        "QNAM", "QVAL"),
                                ds("RELREC", "STUDYID", "RDOMAIN", "USUBJID", "IDVAR", "IDVARVAL",
                                        "RELTYPE", "RELID"))))
                .build();
    }


    private static StoredProduct model()
    {
        StoredDataset suppqual = ds("SUPPQUAL", MODEL_SUPPQUAL.toArray(String[]::new));
        StoredDataset relrec = ds("RELREC", MODEL_RELREC.toArray(String[]::new));
        return StoredProduct.builder().key("models/sdtm/2-0").name("SDTM v2.0").version("2.0")
                .classes(List.of(
                        klass("General Observations",
                                List.of(variable("STUDYID", "1", "Identifier"),
                                        variable("DOMAIN", "2", "Identifier"),
                                        variable("USUBJID", "3", "Identifier"),
                                        variable("--SEQ", "4", "Identifier"))),
                        klass("Events", List.of(variable("--TERM", "10", "Topic"))),
                        klass("Relationship", List.of(), suppqual, relrec)))
                .datasets(List.of(suppqual, relrec)).build();
    }
}
