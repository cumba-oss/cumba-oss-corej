package net.cumba.corej.core.exec;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * A Library provider that serves fixed variable rows through the class-aware walk
 * ({@link MetadataProvider#getStandardVariablesDetailed}) and nothing else — the shape a
 * store-backed provider hands {@link StandardVariableSelector}. A row without a {@code role} key is
 * how the store answers an ADaM variable ({@code LibraryVariableAttributes}: ADaM rows carry no
 * role); a blank {@code role} is how it keeps an empty one ({@code StandardVariable.putAttr}).
 *
 * <p>
 * {@code PLAN-bugfix-finding-keys-null-role}: shared by the finding-key and
 * {@code natural_key_variables} tests (a small fake, no Mockito).
 * </p>
 */
final class VariableRowsLibrary implements MetadataProvider
{

    private final List<Map<String, String>> rows;

    /**
     * A provider answering {@code aRows} for every dataset.
     *
     * @param aRows
     *            the variable attribute maps, in library order
     */
    VariableRowsLibrary(List<Map<String, String>> aRows)
    {
        rows = List.copyOf(aRows);
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        return rows;
    }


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
        return List.of();
    }


    @Override
    public boolean isDomainCustom(String domain)
    {
        return false;
    }


    @Override
    public List<String> getCodelistTerms(String codelist)
    {
        return List.of();
    }


    @Override
    public Map<String, String> getVariableMetadata(String domain, String variable)
    {
        return Map.of();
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
    public Optional<Boolean> isCodelistExtensible(String codelist)
    {
        return Optional.empty();
    }


    @Override
    public @Nullable String getStandard()
    {
        return null;
    }
}
