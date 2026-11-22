package net.cumba.corej.core.report.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;
import net.cumba.corej.core.report.ReportSections;
import net.cumba.corej.core.report.ReportWriter;

/**
 * Serialises {@link ReportSections} as JSON in the exact shape produced by the Python CORE engine
 * ({@code cdisc_rules_engine.services.reporting.json_report.JsonReport}).
 *
 * <h2>This class owns bytes, and nothing else</h2>
 *
 * <p>
 * <em>What</em> the report says is decided by {@code ReportAssembler} in the engine; the
 * <em>document</em> — the nested map whose key order is the published schema — is
 * {@link ReportSections#toExportDocument()} / {@link ReportSections#toCombinedExportDocument()},
 * also in the engine, beside its {@code fromExportDocument} inverse. All that is left here is
 * handing that document to Jackson, which is why this module is the only one of the three layers
 * that a deployment can leave out.
 * </p>
 *
 * <h2>Document structure</h2>
 *
 * <pre>{@code
 * v1 ("json")   : Conformance_Details, Dataset_Details, Issue_Summary, Issue_Details,
 *                 Rules_Report, Skipped_Rules
 * v2 ("json-2") : Report_Version, Conformance_Details, Dataset_Details, Issue_Summary,
 *                 Findings, Rules_Report, Skipped_Rules
 * }</pre>
 *
 * <h2>v2 versions: {@code "2.0"}, {@code "2.1"}, {@code "2.2"} and {@code "2.3"}</h2>
 *
 * <p>
 * {@code Report_Version} is {@code "2.1"} exactly when a finding carries one of the two fields that
 * version adds ({@code PLAN-feature-finding-merge-view} FMV-R5, FMV-R11), else {@code "2.0"} — so a
 * report without a merge finding stays readable by every reader of {@code "2.0"}, which refuses a
 * field it does not know:
 * </p>
 * <ul>
 * <li>finding-level {@code merge} — the merge the rule was evaluated on, for a finding of a rule
 * that ran on a merged evaluation view ({@code Match_Datasets} partners, {@code Child} parents,
 * RELREC domains, supplemental qualifiers the rule names): the JSON form of
 * {@code net.cumba.datatable.report.FindingMerge} — {@code stages} (one list of parts per merge
 * step, each part with its kind, qualifier, resolved member names, keys, join type and
 * cardinality), {@code standard}, {@code primaryDomain}, {@code replayable};</li>
 * <li>row-level {@code partners} — on a row that names a record, one entry per part of the merge in
 * the order of the stages' parts: the 1-based row of the partner record in its data set, or
 * {@code ""} where the part supplied no record or records none (a supplemental part, a split
 * domain). A finding's record rows carry it all or none.</li>
 * </ul>
 * <p>
 * {@code Report_Version} is {@code "2.2"} exactly when a finding's {@code merge} carries a
 * <b>function part</b> ({@code PLAN-feature-finding-merge-function-partners} FP-D2, FP-D8): the
 * partner a rule reads through a keyed cross-dataset function ({@code read_value(COUNTRY,
 * domain=DM, group=[USUBJID])}, {@code record_count(domain=APRELSUB, group=[APID])}), a keyed part
 * in a stage after the {@code Match_Datasets} stages with five more fields — {@code function},
 * {@code filtered} (written only when {@code true}), {@code selects} ({@code RECORD} /
 * {@code GROUP}), {@code target} and {@code via}. A reader of {@code "2.0"} / {@code "2.1"} refuses
 * those fields, so a report without a function part keeps its {@code "2.1"} / {@code "2.0"} and its
 * bytes.
 * </p>
 * <p>
 * {@code Report_Version} is {@code "2.3"} exactly when a finding's {@code merge} was read under
 * SENDIG 3.0 — its {@code standard} is {@code SEND_3_0}, whose RELREC relationships relate subject
 * rows only within one animal (EG-CG-W5R-1). A reader of {@code "2.2"} or older refuses the value;
 * only a merge with a RELREC part records it (any other merge records {@code SEND}), so every other
 * report keeps its version and its bytes.
 * </p>
 *
 * <h2>v1 is FROZEN (owner ruling, 2026-08-11)</h2>
 *
 * <p>
 * Two v1 traits read like defects and are not. Zero-row findings are omitted from
 * {@code Issue_Details}, and {@code Issue_Limit_Per_Sheet} is always JSON {@code null} even though
 * the XLSX writer substitutes a real limit into the same section map. Both are <em>by decision, not
 * by oversight</em>: v1 is a <b>published consumer schema</b>, and changing it silently is the
 * failure mode. The fix belongs in v2, whose {@code Findings} array already keeps dataset-scoped
 * zero-row findings. Both sites are annotated in {@code ReportAssembler}, next to the code that
 * implements them.
 * </p>
 */
public final class JsonReportWriter implements ReportWriter
{

    private final boolean combined;

    /**
     * @param aCombined
     *            {@code true} for the v2 combined-finding document, {@code false} for v1
     */
    public JsonReportWriter(boolean aCombined)
    {
        combined = aCombined;
    }


    @Override
    public void write(ReportSections aSections, OutputStream aOut) throws IOException
    {
        Map<String, Object> document = combined ? aSections.toCombinedExportDocument()
                : aSections.toExportDocument();
        // A fresh mapper per write: this is a once-per-report call, and a shared mutable mapper
        // would be a concurrency hazard for no measurable gain.
        ObjectMapper mapper = new ObjectMapper();
        mapper.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
        mapper.writeValue(aOut, document);
    }
}
