package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.cumba.datatable.manager.IDataTableManager;
import org.junit.jupiter.api.Test;

/**
 * CDC-T17 ({@code PLAN-feature-remote-collected-date-convention}, CDC-D9):
 * {@link StudyValidationParams.Builder#datasetDomainAliasDeclarations(List)} reads the raw
 * {@code NAME=DOMAIN} declarations every surface hands it (CLI {@code --dataset-domain}, REST
 * {@code datasetDomains}, the data browser's "Dataset Domains") through the same normaliser as
 * {@link StudyValidationParams.Builder#datasetDomainAliases(Map)}, keeping every repetition, so one
 * dataset declared with two domains is refused rather than one of them silently kept.
 */
class StudyValidationParamsAliasDeclarationsTest
{

    /** {@code build()} requires a manager; these cases never call it. */
    private static final IDataTableManager NO_CALLS = (IDataTableManager) Proxy
            .newProxyInstance(IDataTableManager.class.getClassLoader(), new Class<?>[]
            {
                    IDataTableManager.class
            }, (aProxy, aMethod, aArgs) ->
            {
                throw new UnsupportedOperationException(aMethod.getName());
            });

    private static StudyValidationParams.Builder builder()
    {
        return StudyValidationParams.builder().manager(NO_CALLS);
    }


    private static Map<String, String> aliases(List<String> aDeclarations)
    {
        return builder().datasetDomainAliasDeclarations(aDeclarations).build()
                .datasetDomainAliases();
    }


    @Test
    void oneDeclarationIsTheAlias()
    {
        assertEquals(Map.of("AE_EXPORT", "AE"), aliases(List.of("AE_EXPORT=AE")));
        assertEquals(Map.of("AE_EXPORT", "AE", "CM_EXPORT", "CM"),
                aliases(List.of(" ae_export = ae ", "CM_EXPORT=CM")),
                "stripped and upper-cased as the Map form");
    }


    @Test
    void theSameDatasetTwiceWithOneDomainIsAccepted()
    {
        assertEquals(Map.of("AE_EXPORT", "AE"), aliases(List.of("ae_export=AE", "ae_export=AE")));
        assertEquals(Map.of("AE_EXPORT", "AE"), aliases(List.of("AE_EXPORT=AE", "ae_export=ae")));
    }


    @Test
    void oneDatasetWithTwoDomainsIsRefusedNamingBoth()
    {
        IllegalArgumentException same = assertThrows(IllegalArgumentException.class,
                () -> aliases(List.of("AE_EXPORT=AE", "AE_EXPORT=CM")));
        assertTrue(same.getMessage().contains("AE_EXPORT") && same.getMessage().contains("AE")
                && same.getMessage().contains("CM"), same.getMessage());
        IllegalArgumentException ext = assertThrows(IllegalArgumentException.class,
                () -> aliases(List.of("AE_EXPORT=AE", "ae_export.xpt=CM")));
        assertEquals("dataset AE_EXPORT.XPT is aliased to two domains: AE and CM", ext.getMessage(),
                "a name differing only in case and extension is the same member");
    }


    @Test
    void aDeclarationWithoutDomainOrNameIsRefused()
    {
        IllegalArgumentException noEq = assertThrows(IllegalArgumentException.class,
                () -> aliases(List.of("AE_EXPORT")));
        assertTrue(noEq.getMessage().startsWith("a dataset domain alias is NAME=DOMAIN"),
                noEq.getMessage());
        assertThrows(IllegalArgumentException.class, () -> aliases(List.of("=AE")));
        assertThrows(IllegalArgumentException.class, () -> aliases(List.of("AE_EXPORT=A E")));
        assertThrows(IllegalArgumentException.class,
                () -> aliases(Arrays.asList("AE_EXPORT=AE", null)), "a null declaration is blank");
    }


    @Test
    void nullOrEmptyClears()
    {
        assertEquals(Map.of(), builder().datasetDomainAliasDeclarations(List.of("AE_EXPORT=AE"))
                .datasetDomainAliasDeclarations(null).build().datasetDomainAliases());
        assertEquals(Map.of(), aliases(List.of()));
    }


    @Test
    void theMapFormKeepsItsBehaviour()
    {
        assertEquals(Map.of("AE_EXPORT", "AE"), builder()
                .datasetDomainAliases(Map.of("ae_export", "ae")).build().datasetDomainAliases());
        assertThrows(IllegalArgumentException.class, () -> builder()
                .datasetDomainAliases(Map.of("AE_EXPORT", "AE", "ae_export.xpt", "CM")));
        assertEquals(Map.of(), builder().datasetDomainAliases(null).build().datasetDomainAliases());
    }
}
