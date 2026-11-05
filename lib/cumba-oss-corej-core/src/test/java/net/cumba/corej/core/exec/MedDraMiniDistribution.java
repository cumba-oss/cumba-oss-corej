package net.cumba.corej.core.exec;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.cumba.datatable.dictionary.convert.MedDraConverter;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.dictionary.house.ValueMapDictionary;

/**
 * {@code PLAN-meddra-code-term-pairs}: a synthetic MedDRA {@code MedAscii} distribution (MedDRA is
 * licensed), converted by the real {@link MedDraConverter} — never a hand-written {@code decodes}
 * section (the G-24 lesson: a fixture in a shape the converter never writes proves nothing about
 * the converter's output). The shapes the code&harr;term pair must tell apart:
 * <ul>
 * <li>PTs {@code 10000001 Alpha}, {@code 10000002 Beta}, {@code 10000003 Gamma},
 * {@code 10000004 Delta};</li>
 * <li>the LLT {@code 50000003 Gamma} (under the PT Alpha): an LLT code whose LLT name is also a PT
 * name — the cross-level hazard, a mis-coded PT that an unscoped read of every {@code decodes}
 * level would pass;</li>
 * <li>the LLT {@code 50000005 Epsilon}: an LLT-only pair;</li>
 * <li>both non-self LLTs sit under the PT {@code Alpha}: house format 3's LLT level names that PT
 * (PLAN-engine-corpus-unowned-gaps UG-5), so a converter writing an LLT under itself is told
 * apart;</li>
 * <li>the HLT {@code 20000003 Beta}: an HLT code whose name is also a PT name.</li>
 * </ul>
 */
public final class MedDraMiniDistribution
{

    private MedDraMiniDistribution()
    {
    }


    /**
     * Writes the distribution's {@code *.asc} files into {@code aRawDir} and converts it.
     *
     * @param aRawDir
     *            an empty directory
     * @return the converter's document, with the installer's header fields ({@code type},
     *         {@code version}, {@code house_format} 3) in front, as an installed file carries them
     * @throws IOException
     *             on a write or conversion failure
     */
    public static ObjectNode convert(Path aRawDir) throws IOException
    {
        Files.createDirectories(aRawDir);
        write(aRawDir, "llt.asc", "10000001$Alpha$10000001$", "10000002$Beta$10000002$",
                "50000003$Gamma$10000001$", "10000004$Delta$10000004$",
                "50000005$Epsilon$10000001$");
        write(aRawDir, "pt.asc", "10000001$Alpha$$40000001$", "10000002$Beta$$40000001$",
                "10000003$Gamma$$40000002$", "10000004$Delta$$40000002$");
        write(aRawDir, "hlt.asc", "20000001$Hlt One$", "20000002$Hlt Two$", "20000003$Beta$");
        write(aRawDir, "hlgt.asc", "30000001$Hlgt One$", "30000002$Hlgt Two$");
        write(aRawDir, "soc.asc", "40000001$Soc One$S1$", "40000002$Soc Two$S2$");
        write(aRawDir, "mdhier.asc",
                "10000001$20000001$30000001$40000001$Alpha$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000002$20000001$30000001$40000001$Beta$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000003$20000002$30000002$40000002$Gamma$Hlt Two$Hlgt Two$Soc Two$S2$$40000002$Y$",
                "10000004$20000003$30000002$40000002$Delta$Beta$Hlgt Two$Soc Two$S2$$40000002$Y$");
        write(aRawDir, "meddra_release.asc", "27.0$English$$");
        ObjectNode converted = new MedDraConverter().convert(aRawDir);
        ObjectNode installed = new ObjectMapper().createObjectNode();
        installed.put("type", "meddra");
        installed.put("version", "27.0");
        installed.put(ValueMapDictionary.HOUSE_FORMAT, ValueMapDictionary.HOUSE_FORMAT_3);
        installed.setAll(converted);
        return installed;
    }


    /**
     * The same document as house format 1 wrote it: no {@code decodes}, no {@code house_format}.
     *
     * @param aHouseFile
     *            a {@link #convert} result
     * @return a copy without the house-format-2 parts
     */
    public static ObjectNode houseFormat1(ObjectNode aHouseFile)
    {
        ObjectNode legacy = aHouseFile.deepCopy();
        legacy.remove(ValueMapDictionary.DECODES);
        legacy.remove(ValueMapDictionary.HOUSE_FORMAT);
        return legacy;
    }


    /**
     * The provider a run consults, loaded from a dictionaries directory holding {@code aHouseFile}
     * as {@code meddra.json} — the production load path ({@code loadDirectory}: the ENGINE profile,
     * the file cache).
     *
     * @param aDir
     *            an empty directory
     * @param aHouseFile
     *            the house file
     * @return the provider
     * @throws IOException
     *             on a write or load failure
     */
    public static RuntimeDictionaryProvider install(Path aDir, ObjectNode aHouseFile)
        throws IOException
    {
        Files.createDirectories(aDir);
        Files.writeString(aDir.resolve("meddra.json"), aHouseFile.toString(),
                StandardCharsets.UTF_8);
        return RuntimeDictionaryProvider.loadDirectory(aDir);
    }


    private static void write(Path aDir, String aFileName, String... aLines) throws IOException
    {
        Files.writeString(aDir.resolve(aFileName), String.join("\n", aLines) + "\n",
                StandardCharsets.UTF_8);
    }
}
