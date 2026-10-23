package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.net.URL;
import java.util.Enumeration;
import java.util.Objects;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VersionInfo}: classpath lookup by artifactId, lookup by a class's own code
 * location, and the "unknown" fallbacks.
 */
class VersionInfoTest
{

    @Test
    void forArtifact_loadsThisModulesFilteredVersion()
    {
        VersionInfo info = VersionInfo.forArtifact("cumba-oss-corej-core");

        assertEquals("cumba-oss-corej-core", info.artifactId());
        // version is filtered from ${project.version} (always resolved); never blank or a
        // placeholder
        assertFalse(info.version().isBlank(), "version should be filtered");
        assertFalse(info.version().contains("${"), "version placeholder should be resolved");
        assertFalse("unknown".equals(info.version()), "version should be the real build version");
    }


    @Test
    void forArtifact_unknownArtifactYieldsAllUnknown()
    {
        VersionInfo info = VersionInfo.forArtifact("no-such-artifact-" + getClass().getName());

        assertEquals("unknown", info.artifactId());
        assertEquals("unknown", info.version());
    }


    @Test
    void of_resolvedPropertiesArePassedThrough()
    {
        Properties p = new Properties();
        p.setProperty("artifactId", "demo");
        p.setProperty("version", "1.2.3");

        VersionInfo info = VersionInfo.of(p);

        assertEquals("demo", info.artifactId());
        assertEquals("1.2.3", info.version());
    }


    @Test
    void of_unresolvedPlaceholderBlankAndMissingCountAsUnknown()
    {
        Properties p = new Properties();
        p.setProperty("artifactId", "${project.artifactId}"); // unfiltered placeholder
        p.setProperty("version", "   "); // blank

        VersionInfo info = VersionInfo.of(p);

        assertEquals("unknown", info.artifactId());
        assertEquals("unknown", info.version());
    }


    @Test
    void of_emptyPropertiesYieldsAllUnknown()
    {
        VersionInfo info = VersionInfo.of(new Properties());

        assertTrue("unknown".equals(info.artifactId()) && "unknown".equals(info.version()));
    }

    // ------------------------------------------------------------------
    // forClass — PLAN-report-conformance-fields D4 (P1)
    // ------------------------------------------------------------------


    /**
     * P1a/b: the engine's own class resolves to the engine's own metadata — the artifact id is this
     * module's (asserted by suffix, so the test reads the same in the OSS twin) and the version is
     * the same one {@link VersionInfo#forArtifact} finds under that id.
     */
    @Test
    void forClass_resolvesTheJarContainingTheClass()
    {
        VersionInfo own = VersionInfo
                .forClass(net.cumba.corej.core.run.StudyValidationService.class);

        assertTrue(own.artifactId().endsWith("corej-core"),
                "expected this module's artifact id, got " + own.artifactId());
        assertNotEquals("unknown", own.version(), "version should be the real build version");
        assertEquals(VersionInfo.forArtifact(own.artifactId()).version(), own.version());
    }


    /**
     * P1c — the discriminating control: a class from ANOTHER jar does not answer with the engine's
     * metadata. {@code ValidationReport} lives in the datatable jar, which carries no
     * {@code version.properties} (the copies nothing read were deleted, internally by
     * PLAN-dead-code-followups F-6 and in the OSS stack by PLAN-oss-twin-alignment-sweep D4), so it
     * reads {@code "unknown"}, not the engine's metadata. A lookup that took "the first
     * {@code version.properties} on the classpath" instead of the class's own location fails here
     * (verified by sabotage, see the plan's status record).
     */
    @Test
    void forClass_aClassFromAnotherJarDoesNotAnswerWithTheEnginesMetadata()
    {
        VersionInfo engine = VersionInfo
                .forClass(net.cumba.corej.core.run.StudyValidationService.class);
        VersionInfo other = VersionInfo.forClass(net.cumba.datatable.report.ValidationReport.class);

        assertNotEquals("unknown", engine.artifactId(),
                "CONTROL FAILED: the engine did not resolve");
        assertNotEquals(engine.artifactId(), other.artifactId(),
                "a datatable class must not resolve to the engine's version.properties");
    }


    /** P1d: a bootstrap-loaded class has no loader and no location — all-unknown, never an NPE. */
    @Test
    void forClass_bootstrapClassYieldsAllUnknown()
    {
        VersionInfo info = VersionInfo.forClass(String.class);

        assertEquals("unknown", info.artifactId());
        assertEquals("unknown", info.version());
    }

    // ------------------------------------------------------------------
    // the unreadable / unmatched code location — the "unknown" fallbacks of the lookups
    // ------------------------------------------------------------------

    /**
     * A loader that defines its own copy of {@link VersionInfo} (child-first, from the parent's
     * bytes) and answers the two resource lookups the class makes as the test needs: the class
     * file's own URL ({@code getResource}), and the {@code version.properties} enumeration, which
     * can be made to fail as an unreadable classpath does.
     */
    private static final class LocationLoader extends ClassLoader
    {

        private static final String NAME = VersionInfo.class.getName();

        private final URL classUrl;

        private final boolean unreadable;

        LocationLoader(URL aClassUrl, boolean anUnreadable)
        {
            super(VersionInfoTest.class.getClassLoader());
            classUrl = aClassUrl;
            unreadable = anUnreadable;
        }


        @Override
        protected Class<?> loadClass(String aName, boolean aResolve) throws ClassNotFoundException
        {
            if (!NAME.equals(aName))
            {
                return super.loadClass(aName, aResolve);
            }
            synchronized (getClassLoadingLock(aName))
            {
                Class<?> own = findLoadedClass(aName);
                if (own != null)
                {
                    return own;
                }
                try (InputStream in = Objects.requireNonNull(
                        getParent().getResourceAsStream(NAME.replace('.', '/') + ".class")))
                {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(aName, bytes, 0, bytes.length);
                }
                catch (IOException ex)
                {
                    throw new ClassNotFoundException(aName, ex);
                }
            }
        }


        @Override
        public URL getResource(String aName)
        {
            return classUrl;
        }


        @Override
        public Enumeration<URL> getResources(String aName) throws IOException
        {
            if (unreadable)
            {
                throw new IOException("unreadable classpath");
            }
            return super.getResources(aName);
        }


        /** This loader's own {@code VersionInfo} class. */
        Class<?> versionInfo() throws ClassNotFoundException
        {
            return loadClass(NAME);
        }
    }

    /** The real URL of {@code VersionInfo}'s class file — it ends with the class path. */
    private static URL ownClassUrl()
    {
        return Objects.requireNonNull(VersionInfo.class.getClassLoader()
                .getResource(VersionInfo.class.getName().replace('.', '/') + ".class"));
    }


    /** {@code forArtifact} called on a loader's own copy of the class, read back as text. */
    private static String forArtifactThrough(LocationLoader aLoader, String anArtifactId)
        throws ReflectiveOperationException
    {
        Class<?> own = aLoader.versionInfo();
        Object info;
        try
        {
            info = own.getMethod("forArtifact", String.class).invoke(null, anArtifactId);
        }
        catch (InvocationTargetException ex)
        {
            throw new AssertionError("forArtifact must never throw", ex.getCause());
        }
        assertNotNull(info, "forArtifact must never answer null");
        return own.getMethod("artifactId").invoke(info) + "/"
                + own.getMethod("version").invoke(info);
    }


    /**
     * {@code forArtifact}: an enumeration of {@code version.properties} that fails is all-unknown,
     * never an exception and never {@code null}. The control is the same loader with a readable
     * classpath, which finds this module's metadata — so the "unknown" is the failure's, not the
     * loader's.
     */
    @Test
    void forArtifact_anUnreadableClasspathYieldsAllUnknown() throws ReflectiveOperationException
    {
        // the module's own artifactId, read from its own metadata rather than spelled, so the
        // internal and the OSS twin (cumba-corej-core / cumba-oss-corej-core) share this test
        String own = VersionInfo.forClass(VersionInfo.class).artifactId();
        assertTrue(own.endsWith("corej-core"), "CONTROL FAILED: this module's artifactId " + own);
        String readable = forArtifactThrough(new LocationLoader(ownClassUrl(), false), own);
        assertTrue(readable.startsWith(own + "/") && !readable.endsWith("/unknown"),
                "CONTROL FAILED: the readable loader did not find this module, got " + readable);

        assertEquals("unknown/unknown",
                forArtifactThrough(new LocationLoader(ownClassUrl(), true), own));
    }


    /**
     * {@code forClass}: a class whose own resource URL does not end in its class-file path has no
     * determinable code location — all-unknown. The control is the same loader answering the true
     * URL, which resolves this module's metadata.
     */
    @Test
    void forClass_aClassUrlThatIsNotTheClassFileYieldsAllUnknown() throws Exception
    {
        VersionInfo control = VersionInfo
                .forClass(new LocationLoader(ownClassUrl(), false).versionInfo());
        assertTrue(control.artifactId().endsWith("corej-core"),
                "CONTROL FAILED: the true class URL did not resolve, got " + control);

        URL elsewhere = URI.create("file:/no/such/location/moved.bin").toURL();
        assertEquals(new VersionInfo("unknown", "unknown"),
                VersionInfo.forClass(new LocationLoader(elsewhere, false).versionInfo()));
    }


    /**
     * {@code forClass}: the class's location is determinable but the loader cannot enumerate
     * {@code version.properties} — all-unknown, never an exception.
     */
    @Test
    void forClass_anUnreadableClasspathYieldsAllUnknown() throws Exception
    {
        assertEquals(new VersionInfo("unknown", "unknown"),
                VersionInfo.forClass(new LocationLoader(ownClassUrl(), true).versionInfo()));
    }
}
