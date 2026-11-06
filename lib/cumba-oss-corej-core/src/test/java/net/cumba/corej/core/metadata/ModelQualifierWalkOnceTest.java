package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.corej.core.exec.QualifierLabel;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-model-qualifier-fragment} code review L3 (perf first): the model qualifier
 * walk behind {@code model_qualifier_label} / {@code model_qualifier_name} runs ONCE per provider,
 * not once per distinct argument — N distinct names and labels, of both directions, cost one walk.
 * The counting seam is the provider's own walk counter (no Mockito); the answers are asserted
 * beside the count, so a walk skipped by a wrong cache cannot pass for a walk saved.
 */
class ModelQualifierWalkOnceTest
{

    private static final StoredProduct MODEL = StoredProduct.builder().key("sdtm/2-0").name("SDTM")
            .version("2-0")
            .classes(List.of(
                    modelClass("Interventions", var("--TRT", "Name of Treatment", "Topic"),
                            var("--DOSE", "Dose", null),
                            var("--DECOD", "Standardized Medication Name", null)),
                    modelClass("Events", var("--TERM", "Reported Term", "Topic"),
                            var("--SEV", "Severity/Intensity", null),
                            var("--DECOD", "Dictionary-Derived Term", null),
                            var("--OCCUR", "Occurrence Indicator", null))))
            .build();

    @Test
    void nDistinctArgumentsOfBothDirectionsWalkTheModelOnce()
    {
        MetadataLibraryProvider p = provider(MODEL);
        assertEquals(0, p.modelQualifierWalks(), "the walk is lazy");

        assertEquals(new QualifierLabel.Label("Severity/Intensity"),
                p.getModelQualifierLabel("SEV"));
        assertEquals(new QualifierLabel.Label("Dose"), p.getModelQualifierLabel("DOSE"));
        assertEquals(new QualifierLabel.Label("Occurrence Indicator"),
                p.getModelQualifierLabel("OCCUR"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("DECOD"),
                "two disagreeing roots");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("TERM"), "the Topic");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("XYZ"));

        assertEquals(new QualifierName.Name("SEV"), p.getModelQualifierName("Severity/Intensity"));
        assertEquals(new QualifierName.Name("DECOD"),
                p.getModelQualifierName("Dictionary-Derived Term"));
        assertEquals(new QualifierName.Name("DECOD"),
                p.getModelQualifierName("Standardized Medication Name"));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName("Reported Term"));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Longest Diameter"));

        assertEquals(1, p.modelQualifierWalks(),
                "eleven distinct arguments of both directions, one walk");

        // a repeat is the per-argument cache's, and still no walk
        p.getModelQualifierLabel("SEV");
        p.getModelQualifierName("Dose");
        assertEquals(1, p.modelQualifierWalks());
    }


    @Test
    void eachProviderWalksItsOwnModelAndAnUnservedOneNever()
    {
        MetadataLibraryProvider first = provider(MODEL);
        MetadataLibraryProvider second = provider(MODEL);
        first.getModelQualifierLabel("SEV");
        second.getModelQualifierName("Dose");
        assertEquals(1, first.modelQualifierWalks());
        assertEquals(1, second.modelQualifierWalks());

        MetadataLibraryProvider unserved = provider(null);
        assertSame(QualifierLabel.UNSERVABLE, unserved.getModelQualifierLabel("SEV"));
        assertSame(QualifierName.UNSERVABLE, unserved.getModelQualifierName("Dose"));
        assertEquals(0, unserved.modelQualifierWalks(), "no model product, nothing to walk");
    }


    private static MetadataLibraryProvider provider(@Nullable StoredProduct aModel)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        StoredCtPackage ct = new StoredCtPackage("sdtmct-2026-03-27", List.of());
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(ct), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, aModel, "sdtmig", "3-4", ct.id(),
                ct, null);
    }


    private static StoredClass modelClass(String aName, StoredVariable... aVariables)
    {
        return new StoredClass(aName, aName, null, List.of(aVariables), List.of(), null, List.of(),
                List.of(), List.of());
    }


    private static StoredVariable var(String aName, String aLabel, @Nullable String aRole)
    {
        return StoredVariable.builder().name(aName).label(aLabel).role(aRole).build();
    }
}
