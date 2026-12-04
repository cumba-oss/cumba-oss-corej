package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.LfJson;

/**
 * The licence of a rule corpus as its generated {@code packages.json} names it: the copyright
 * statement and the SPDX identifier, parsed from the corpus's own {@code LICENSE} text
 * ({@link #parse}) — one parser for every driver, the corpus generator reading the file from disk
 * and the rule editor from a branch. This jar carries no corpus's licence: the values are inputs.
 *
 * <p>
 * The section ({@link #section()}) is a top-level {@code "license"} object of the manifest only.
 * Every engine refuses an unknown top-level key in a package file, while the manifest record reads
 * with unknown keys ignored, so the section rides on the one file the engine resolves every package
 * through — injected into the serialised manifest as a JSON tree edit ({@link #withLicense}), never
 * a component of the record, which would drop it on read and on write alike.
 * </p>
 *
 * @param copyright
 *            the copyright statement, e.g. {@code Copyright (C) 2030 Example}
 * @param spdx
 *            the SPDX licence identifier, e.g. {@code MIT}
 */
public record CorpusLicenseText(String copyright, String spdx)
{

    /** The top-level manifest key of the section. */
    public static final String KEY = "license";

    /** The licence file shipped beside the manifest. */
    public static final String FILE = "LICENSE";

    /** The (1-based) line of a {@code LICENSE} text that carries the copyright statement. */
    public static final int COPYRIGHT_LINE = 1;

    /** The (1-based) line of a {@code LICENSE} text that carries the SPDX identifier. */
    public static final int SPDX_LINE = 5;

    private static final String COPYRIGHT_WORD = "Copyright";

    /** An SPDX identifier after its tag: letters, digits, {@code .}, {@code -}, {@code +}. */
    private static final Pattern SPDX_ID = Pattern
            .compile("SPDX-License-Identifier:\\s*([A-Za-z0-9][A-Za-z0-9.+-]*)");

    /**
     * What may follow the identifier on its line: the closing parenthesis and the sentence's full
     * stop, nothing else — never a compound expression's {@code OR}, {@code AND} or {@code WITH}.
     */
    private static final Pattern SPDX_TAIL = Pattern.compile("\\s*\\)?\\.?\\s*");

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT).defaultPrettyPrinter(LfJson.prettyPrinter())
            .build();

    /**
     * Both values present and non-blank.
     *
     * @param copyright
     *            the copyright statement
     * @param spdx
     *            the SPDX identifier
     */
    public CorpusLicenseText
    {
        Objects.requireNonNull(copyright, "copyright");
        Objects.requireNonNull(spdx, "spdx");
        if (copyright.isBlank() || spdx.isBlank())
        {
            throw new IllegalArgumentException("a corpus licence names a copyright and an SPDX"
                    + " identifier: '" + copyright + "', '" + spdx + "'");
        }
    }


    /**
     * Parses a corpus {@code LICENSE} text: the copyright statement is line
     * {@value #COPYRIGHT_LINE} from the word {@code Copyright} to the line's end, without the
     * sentence's closing full stop — one trailing {@code .} is always dropped, so a holder whose
     * name ends in an abbreviation loses that dot too ({@code Example Inc.} reads
     * {@code Example Inc}); the SPDX identifier is the single token after
     * {@code SPDX-License-Identifier:} on line {@value #SPDX_LINE} (the closing parenthesis and
     * full stop after it are not part of it, and nothing else may follow it: a compound expression
     * such as {@code Apache-2.0 OR MIT} or {@code GPL-2.0-only WITH Classpath-exception-2.0} is
     * refused, never read as its first identifier). Line endings may be {@code \n} or {@code \r\n};
     * a leading byte-order mark is ignored.
     *
     * @param aLicense
     *            the {@code LICENSE} file's text
     * @return the parsed licence
     * @throws IllegalArgumentException
     *             when either line does not carry its value — a reflowed {@code LICENSE} fails
     *             loudly, it never ships a section read off the wrong line — or line
     *             {@value #SPDX_LINE} carries a compound SPDX expression
     */
    public static CorpusLicenseText parse(String aLicense)
    {
        String text = aLicense.startsWith("﻿") ? aLicense.substring(1) : aLicense;
        List<String> lines = text.lines().toList();
        String first = lines.isEmpty() ? "" : lines.get(COPYRIGHT_LINE - 1);
        int at = first.indexOf(COPYRIGHT_WORD);
        if (at < 0)
        {
            throw new IllegalArgumentException(
                    "LICENSE line " + COPYRIGHT_LINE + " carries no copyright statement (no '"
                            + COPYRIGHT_WORD + "'): '" + first + "'");
        }
        String copyright = first.substring(at).strip();
        if (copyright.endsWith("."))
        {
            copyright = copyright.substring(0, copyright.length() - 1);
        }
        String fifth = lines.size() < SPDX_LINE ? "" : lines.get(SPDX_LINE - 1);
        Matcher m = SPDX_ID.matcher(fifth);
        if (!m.find())
        {
            throw new IllegalArgumentException("LICENSE line " + SPDX_LINE
                    + " carries no 'SPDX-License-Identifier: <id>': '" + fifth + "'");
        }
        if (!SPDX_TAIL.matcher(fifth.substring(m.end())).matches())
        {
            throw new IllegalArgumentException("LICENSE line " + SPDX_LINE
                    + " carries more than one SPDX identifier after 'SPDX-License-Identifier:'"
                    + " (a compound expression is not supported): '" + fifth + "'");
        }
        String spdx = m.group(1);
        while (spdx.endsWith("."))
        {
            spdx = spdx.substring(0, spdx.length() - 1);
        }
        return new CorpusLicenseText(copyright, spdx);
    }


    /**
     * The section itself: {@code {"copyright": …, "spdx": …, "file": "LICENSE"}}.
     *
     * @return a fresh node
     */
    public ObjectNode section()
    {
        ObjectNode s = JSON.createObjectNode();
        s.put("copyright", copyright);
        s.put("spdx", spdx);
        s.put("file", FILE);
        return s;
    }


    /**
     * The licence notice every authored rule file of the corpus opens with — two YAML comment
     * lines, the copyright statement and the SPDX identifier:
     * {@code # <copyright>\n# SPDX-License-Identifier: <spdx>\n}. The rule editor writes it into a
     * new rule's files ({@link RuleTemplates#general}), so a rule names the licence of the corpus
     * it is authored in, never one this jar knows.
     *
     * @return the two header lines, each with its {@code \n}
     */
    public String ruleFileHeader()
    {
        return "# " + copyright + "\n# SPDX-License-Identifier: " + spdx + "\n";
    }


    /**
     * {@code aManifestJson} with the section as its first key, every other key kept in order; a
     * section already present is replaced. Serialised as the manifest writers do (indented,
     * {@code \n} line ends, one trailing newline).
     *
     * @param aManifestJson
     *            a serialised manifest (a JSON object)
     * @return the manifest text with the section
     * @throws IllegalArgumentException
     *             when the text is no JSON object
     * @throws UncheckedIOException
     *             when the text is no JSON
     */
    public String withLicense(String aManifestJson)
    {
        try
        {
            JsonNode root = JSON.readTree(aManifestJson);
            if (!(root instanceof ObjectNode obj))
            {
                throw new IllegalArgumentException("a manifest is a JSON object");
            }
            ObjectNode out = JSON.createObjectNode();
            out.set(KEY, section());
            for (Map.Entry<String, JsonNode> e : obj.properties())
            {
                if (!KEY.equals(e.getKey()))
                {
                    out.set(e.getKey(), e.getValue());
                }
            }
            return JSON.writeValueAsString(out) + "\n";
        }
        catch (JsonProcessingException e)
        {
            throw new UncheckedIOException(e);
        }
    }


    /**
     * Whether the raw manifest text carries exactly this section ({@code readTree}, never the
     * manifest record, which ignores unknown keys).
     *
     * @param aManifestJson
     *            a manifest's raw text
     * @return {@code true} when the {@code license} object equals {@link #section()}
     */
    public boolean carriesLicense(String aManifestJson)
    {
        try
        {
            return section().equals(JSON.readTree(aManifestJson).get(KEY));
        }
        catch (JsonProcessingException e)
        {
            return false;
        }
    }
}
