package net.cumba.corej.core;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;

/**
 * The one way the engine pretty-prints JSON: every line ends with {@code \n}, whatever the
 * platform. Jackson's default object indenter ends lines with the JVM's line separator, so a
 * Windows host wrote CRLF packages and reports; {@code EngineLineEndingGuardTest} keeps platform
 * writers out of the engine.
 */
public final class LfJson
{

    /** The line end of every pretty-printed engine file. */
    public static final String EOL = "\n";

    /** Two spaces per level, as Jackson's default, ending lines with {@code \n}. */
    public static final DefaultIndenter INDENTER = new DefaultIndenter("  ", "\n");

    private LfJson()
    {
    }


    /**
     * Jackson's default pretty printer with the {@code \n} object indenter; arrays keep the default
     * one-line form ({@code [ 1, 2 ]}).
     *
     * @return a new printer (Jackson creates a per-write instance from it, so sharing one is safe)
     */
    public static DefaultPrettyPrinter prettyPrinter()
    {
        return new DefaultPrettyPrinter().withObjectIndenter(INDENTER);
    }
}
