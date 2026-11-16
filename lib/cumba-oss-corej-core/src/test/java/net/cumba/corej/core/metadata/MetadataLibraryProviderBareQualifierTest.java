package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.junit.jupiter.api.Test;

/**
 * The model-qualifier walk ({@code PLAN-engine-model-qualifier-fragment} FQ-D2) keeps a class
 * variable named {@code --<name>} only with a NON-EMPTY {@code <name>}: a variable spelled
 * {@code --} alone names no qualifier, so its label answers no qualifier name.
 */
class MetadataLibraryProviderBareQualifierTest
{

    private static StoredVariable var(String aName, String aLabel)
    {
        return StoredVariable.builder().name(aName).label(aLabel).build();
    }


    private static MetadataProvider provider(StoredProduct aModel)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        StoredCtPackage ct = new StoredCtPackage("sdtmct-2026-03-27", List.of());
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(ct), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, aModel, "sdtmig", "3-4", ct.id(),
                ct, null);
    }


    @Test
    void aBareDoubleDashVariableNamesNoQualifier()
    {
        StoredProduct model = StoredProduct.builder().key("sdtm/2-0").name("SDTM").version("2-0")
                .classes(List.of(new StoredClass("Events", "Events", null,
                        List.of(var("--SEV", "Severity/Intensity"), var("--", "Bare Root")),
                        List.of(), null, List.of(), List.of(), List.of())))
                .build();
        MetadataProvider p = provider(model);
        assertEquals(new QualifierName.Name("SEV"), p.getModelQualifierName("Severity/Intensity"),
                "the control");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName("Bare Root"));
    }
}
