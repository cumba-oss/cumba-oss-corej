package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * {@link CorpusLicenseText} ({@code PLAN-feature-rule-editor-packaging} PK-C2): the copyright and
 * the SPDX identifier parsed from a corpus {@code LICENSE} text — line 1 and line 5 — by the one
 * parser every driver uses, and the manifest's licence section written from them. The fixture is
 * synthetic: this jar carries no corpus's licence.
 */
class CorpusLicenseTextTest
{

    /** A corpus {@code LICENSE} shaped as the corpora's: the values on lines 1 and 5. */
    static final String LICENSE = """
            The rule corpus in this directory is Copyright (C) 2030-2031 Example Holder.

            It is free software: you can redistribute it and/or modify it under the terms of the
            Example Public License as published by the Example Foundation, version 9 of the License
            (SPDX-License-Identifier: EPL-9.0-only).

            It is distributed in the hope that it will be useful.
            """;

    private static final String PLAIN = "{\n  \"generatedFrom\" : \"rules-src\",\n  \"packages\" : [ ]\n}\n";

    @Test
    void theCopyrightIsLineOneAndTheSpdxIdLineFive()
    {
        CorpusLicenseText parsed = CorpusLicenseText.parse(LICENSE);
        assertEquals(
                new CorpusLicenseText("Copyright (C) 2030-2031 Example Holder", "EPL-9.0-only"),
                parsed, "the sentence's full stop and the parentheses are not part of the values");
        assertEquals(parsed, CorpusLicenseText.parse(LICENSE.replace("\n", "\r\n")),
                "CRLF line ends parse the same");
        assertEquals(parsed, CorpusLicenseText.parse("﻿" + LICENSE), "a byte-order mark");
        assertEquals(new CorpusLicenseText("Copyright 2030 X", "MIT"),
                CorpusLicenseText.parse("Copyright 2030 X\n\n\n\nSPDX-License-Identifier: MIT.\n"),
                "a bare tag line, its trailing full stop dropped");
        assertEquals(new CorpusLicenseText("Copyright 2030 X", "GPL-2.0+"),
                CorpusLicenseText.parse("Copyright 2030 X\n\n\n\nSPDX-License-Identifier:GPL-2.0+"),
                "no space after the tag, a + in the id, no line end");
        assertEquals(new CorpusLicenseText("Copyright 2030 Example Inc", "MIT"),
                CorpusLicenseText.parse(
                        "Copyright 2030 Example Inc.\n\n\n\n(SPDX-License-Identifier: MIT).\n"),
                "the sentence's full stop is dropped even where it also ends an abbreviation");
    }


    /** The rule-file header is the parsed values, as two YAML comment lines. */
    @Test
    void theRuleFileHeaderNamesTheParsedLicence()
    {
        assertEquals(
                "# Copyright (C) 2030-2031 Example Holder\n"
                        + "# SPDX-License-Identifier: EPL-9.0-only\n",
                CorpusLicenseText.parse(LICENSE).ruleFileHeader());
    }


    /** The planted control of the line rule: a value on another line is refused, never searched. */
    @Test
    void aLicenseWithoutItsValuesOnTheirLinesIsRefused()
    {
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put("empty", "");
        refused.put("no copyright word on line 1", LICENSE.replace("Copyright", "(c)"));
        refused.put("the copyright on line 2", "\n" + LICENSE);
        refused.put("the copyright on line 2, the SPDX id on line 5",
                "x\nThe corpus is Copyright 2030 X.\n\n\n(SPDX-License-Identifier: MIT).\n");
        refused.put("the SPDX id on line 4",
                LICENSE.replace("version 9 of the License\n", "version 9 of the License "));
        refused.put("too short", "Copyright 2030 X\n");
        refused.put("no id after the tag", LICENSE.replace("EPL-9.0-only", " "));
        refused.put("a compound OR expression",
                LICENSE.replace("EPL-9.0-only", "Apache-2.0 OR MIT"));
        refused.put("a WITH exception",
                LICENSE.replace("EPL-9.0-only", "GPL-2.0-only WITH Classpath-exception-2.0"));
        refused.put("words after the closing parenthesis",
                LICENSE.replace("EPL-9.0-only).", "EPL-9.0-only) or later."));
        List<String> accepted = new ArrayList<>();
        refused.forEach((label, text) ->
        {
            try
            {
                CorpusLicenseText.parse(text);
                accepted.add(label);
            }
            catch (IllegalArgumentException expected)
            {
                // refused, as it must be
            }
        });
        assertEquals(List.of(), accepted, "LICENSE texts the parser accepted");
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> CorpusLicenseText.parse("x\n\n\n\nSPDX-License-Identifier: MIT\n"))
                        .getMessage().startsWith("LICENSE line 1 carries no copyright statement"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> CorpusLicenseText.parse("Copyright X\n\n\n\nMIT\n")).getMessage()
                        .startsWith("LICENSE line 5 carries no 'SPDX-License-Identifier: <id>'"));
        assertEquals(
                "LICENSE line 5 carries more than one SPDX identifier after"
                        + " 'SPDX-License-Identifier:' (a compound expression is not supported): '"
                        + "SPDX-License-Identifier: Apache-2.0 OR MIT'",
                assertThrows(IllegalArgumentException.class,
                        () -> CorpusLicenseText.parse(
                                "Copyright X\n\n\n\nSPDX-License-Identifier: Apache-2.0 OR MIT\n"))
                                        .getMessage());
        assertThrows(IllegalArgumentException.class, () -> new CorpusLicenseText(" ", "MIT"));
        assertThrows(IllegalArgumentException.class, () -> new CorpusLicenseText("C", ""));
    }


    /**
     * The section is the manifest's first key, every other key kept in order; it is replaced, not
     * duplicated; the text is indented with {@code \n} line ends and one trailing newline.
     */
    @Test
    void theSectionIsTheManifestsFirstKey()
    {
        CorpusLicenseText license = new CorpusLicenseText("Copyright (C) 2030 Example", "MIT");
        String licensed = license.withLicense(PLAIN);
        assertEquals("""
                {
                  "license" : {
                    "copyright" : "Copyright (C) 2030 Example",
                    "spdx" : "MIT",
                    "file" : "LICENSE"
                  },
                  "generatedFrom" : "rules-src",
                  "packages" : [ ]
                }
                """, licensed);
        assertEquals(licensed, license.withLicense(licensed), "idempotent");
        assertEquals(licensed, license.withLicense(
                new CorpusLicenseText("Copyright (C) 1999 Other", "Apache-2.0").withLicense(PLAIN)),
                "another section is replaced");
        assertThrows(IllegalArgumentException.class, () -> license.withLicense("[ ]"));
        assertThrows(UncheckedIOException.class, () -> license.withLicense("{"));
    }


    /** The planted control of the section check: absent, altered and present. */
    @Test
    void theSectionCheckSeesAnAbsentOrAlteredSection()
    {
        CorpusLicenseText license = new CorpusLicenseText("Copyright (C) 2030 Example", "MIT");
        String licensed = license.withLicense(PLAIN);
        assertFalse(license.carriesLicense(PLAIN));
        assertTrue(license.carriesLicense(licensed));
        assertFalse(license.carriesLicense(licensed.replace("\"MIT\"", "\"BSD-3-Clause\"")));
        assertFalse(new CorpusLicenseText("Copyright (C) 2030 Example", "BSD-3-Clause")
                .carriesLicense(licensed), "another licence's section");
        assertFalse(license.carriesLicense("{"), "no JSON");
    }
}
