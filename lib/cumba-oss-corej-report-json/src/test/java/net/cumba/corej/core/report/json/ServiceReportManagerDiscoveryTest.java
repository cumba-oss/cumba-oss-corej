package net.cumba.corej.core.report.json;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.report.ReportFormat;
import net.cumba.corej.core.report.ReportWriterSupplier;
import net.cumba.corej.core.report.ServiceReportManager;
import org.junit.jupiter.api.Test;

/**
 * The classpath scan of {@link ServiceReportManager} — its private {@code SupplierFactory}'s
 * {@code getSuppliers()} — asserted as the exact supplier set it discovers on this module's test
 * classpath, in discovery order.
 *
 * <p>
 * Only a writer module can see this: the engine module registers no supplier, so there an empty
 * scan and a working one give the same empty registry. {@link JsonReportSpiTest} compares the names
 * sorted; this test keeps the order (the registry is "in discovery order") and derives the expected
 * set from the registration files themselves as well as from a literal.
 * </p>
 */
class ServiceReportManagerDiscoveryTest
{

    private static final String SERVICES = "META-INF/services/"
            + ReportWriterSupplier.class.getName();

    @Test
    void theScanFindsExactlyThisModulesTwoSuppliersInRegistrationOrder()
    {
        List<ReportFormat> expected = List.of(new ReportFormat("json", ".json"),
                new ReportFormat("json-2", ".v2.json"));

        assertEquals(expected, new ServiceReportManager().getSupportedReportFormats(),
                "a fresh scan finds the v1 and the v2 supplier, in the services file's order");
        assertEquals(expected, ServiceReportManager.getInstance().getSupportedReportFormats(),
                "the shared instance scans the same classpath");
    }


    @Test
    void theScanFindsEverySupplierTheRegistrationFilesList() throws IOException
    {
        List<ReportFormat> registered = new ArrayList<>();
        for (String className : registeredClassNames())
        {
            registered.add(instantiate(className).getReportFormat());
        }

        assertEquals(List.of("json", "json-2"),
                registered.stream().map(ReportFormat::name).toList(),
                "control: the registration files list exactly the two JSON suppliers");
        assertEquals(registered, new ServiceReportManager().getSupportedReportFormats());
    }

    // ------------------------------------------------------------------
    // Local helpers: read the registration files the way the scan does (non-comment lines, first
    // occurrence wins, resources in class-loader order).
    // ------------------------------------------------------------------


    private static Set<String> registeredClassNames() throws IOException
    {
        Set<String> names = new LinkedHashSet<>();
        ClassLoader loader = ServiceReportManager.class.getClassLoader();
        for (URL url : Collections.list(loader.getResources(SERVICES)))
        {
            try (InputStream in = url.openStream();
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(in, StandardCharsets.UTF_8)))
            {
                reader.lines().map(String::trim).filter(l -> !l.isEmpty() && !l.startsWith("#"))
                        .forEach(names::add);
            }
        }
        return names;
    }


    private static ReportWriterSupplier instantiate(String aClassName)
    {
        try
        {
            return Class.forName(aClassName).asSubclass(ReportWriterSupplier.class).getConstructor()
                    .newInstance();
        }
        catch (ReflectiveOperationException e)
        {
            throw new LinkageError("registered supplier " + aClassName + " is not loadable", e);
        }
    }
}
