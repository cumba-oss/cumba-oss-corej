# Cumba OSS coreJ

The CDISC conformance engine of the Cumba OSS stack — a rule-package loader, check
evaluator and operation executor, a pluggable report-writer SPI with JSON and XLSX
writers, a `.cdt` rule-test harness, and a Define-XML conformance validator.

Licensed under the **GNU Affero General Public License v3.0 only**
(see [`LICENSE`](LICENSE)).

## Provenance

The **Java code** in this repository is **original work**: no class is derived from,
ported from, or adapted from third-party source.

Not everything shipped is our own, though. `cumba-oss-corej-define-conformance`
**bundles third-party XML schemas** under their own terms — the CDISC Define-XML
2.0 / 2.1 and ODM schema packages (which CDISC publishes under the MIT License) and the
W3C `xmldsig-core-schema.xsd` (W3C Software Notice and License). Their provenance and
licence record is [`xsd/README.md`](lib/cumba-oss-corej-define-conformance/src/main/resources/xsd/README.md);
the licence texts travel in the jar as `META-INF/NOTICE-xsd.txt`, and the module's
`licenses.xml` lists them for applications that aggregate licences. Third-party test
fixtures carry a provenance note beside them (for example
`lib/cumba-oss-corej-core/src/test/resources/convert/README.md`).

Third-party code is otherwise consumed only as ordinary **Maven dependencies**
(Jackson, Apache POI, commons-compress, pyrolite, Lombok, JSpecify); those carry no
obligation beyond not misrepresenting them.

> Two points of possible confusion. Parts of this code — the
> `cumba-oss-corej-ruletest` harness among them — originate in "dataviewer", the
> internal pre-migration Cumba codebase, not an external project; their Java packages
> were renamed into `net.cumba.corej.*` for this repository. And the engine implements
> the **CDISC CORE conformance rules**; the rule content itself is not in this
> repository (see below).

Depends on **`cumba-oss-commons`** and **`cumba-oss-datatable`**. Both must be on the
classpath first; they are released separately to Maven Central.
The engine compiles against the `cumba-oss-datatable` contract module only;
`cumba-oss-datatable-impl` is a runtime dependency, held by the enforcer rule
`ban-datatable-impl-at-compile` and `ImplFreeMainCodeTest` in every module.

## Modules

| Module | Java package | Purpose |
|---|---|---|
| [`cumba-oss-corej-core`](lib/cumba-oss-corej-core/README.md) | `net.cumba.corej.core` | The engine: rule-package loader, check evaluator, operation executor, report assembler, and the pluggable report-writer SPI. Ships **no** report writer of its own. |
| `cumba-oss-corej-report-json` | `net.cumba.corej.core.report.json` | Registers two formats with the writer SPI — `json` (frozen v1 schema) and `json-2` (combined-finding v2). |
| `cumba-oss-corej-report-xlsx` | `net.cumba.corej.core.report.xlsx` | Registers the `xlsx` format. The only module that puts Apache POI's writer path on the engine classpath, so an engine without it validates normally and simply offers no Excel output. |
| [`cumba-oss-corej-ruletest`](lib/cumba-oss-corej-ruletest/README.md) | `net.cumba.corej.ruletest.cdt` | Rule-test harness: load `.cdt` fixtures, evaluate a single rule against them, compare against expected findings. Ships no JUnit on its main path. |
| `cumba-oss-corej-define-conformance` | `net.cumba.corej.define.conformance` | Define-XML conformance validator implementing the CDISC Define-XML v2.1 Conformance Rules and the PMDA Validation Rules v6.0 Define-XML sheet. |
| [`cumba-oss-corej-authoring`](lib/cumba-oss-corej-authoring/README.md) | `net.cumba.corej.authoring` | The rule authoring API: an authored rule (check YAML, docs sidecar, package standards) → the packaged rule the engine loads, with structured diagnostics; the per-rule half of corpus assembly, shared by the corpus generator and the rule editor. |

## What is not in this repository

- **The rule corpus.** The authored CDISC/FDA/PMDA rule packages are distributed
  separately — the engine loads them at runtime from a rules directory. The engine and
  the content release on different schedules, which is why they are separate.
- **The clients.** The validation CLI lives in `cumba-oss-corej-cli`, the REST API in
  `cumba-oss-corej-rest`, and the browser UI over that API in `cumba-oss-corej-web`.

## The Cumba OSS repositories

```
cumba-oss-commons     help · web-api · cdisc-library · bootstrap
cumba-oss-formats     sas-utils · cdisc-dsj                (independent leaf)
      ▲
cumba-oss-datatable   datatable · impl · cdisc-define · cdisc-metadata-store · study · providers · manager-local · testkit · dictionary
      ▲
cumba-oss-corej       corej-core · report-json · report-xlsx · ruletest · authoring · define-conformance
      ▲
      ├─ cumba-oss-corej-rules             the rule corpus
      ├─ cumba-oss-corej-cli               the validation CLI   (bundles a pinned corpus release)
      ├─ cumba-oss-corej-rest              the REST API         (bundles a pinned corpus release)
      │                                       ◀─ cumba-oss-corej-web              (browser SPA)
      └─ cumba-oss-corej-rule-editor-rest  the rule editor API  (works on a corpus checkout in git)
                                              ◀─ cumba-oss-corej-rule-editor-web  (browser SPA)
```

Dependencies run in one direction only. Build order is `cumba-oss-commons` →
`cumba-oss-formats` → `cumba-oss-datatable` → `cumba-oss-corej`. The six
repositories below `cumba-oss-corej` publish nothing to Maven Central — they ship
signed release assets.

### Engine and corpus compatibility

The engine and the corpus each carry a **rule-language level**: `RuleLanguage.LEVEL` in
`cumba-oss-corej-core` and `rules-src/LANGUAGE-LEVEL` in `cumba-oss-corej-rules` (equal on
`main`). The corpus's build asserts that its level equals the level of the engine it is
built against, and the rule editor shows both. ⚠ The engine does **not** read the level at
run time, so a mismatched corpus is not refused when it loads — it is simply unsupported.
Run a corpus release built against your engine (its `pom.xml` names it as
`dependency.cumba-oss-corej.version`): level 6 shipped with engine `v0.7.0` and corpus
`v0.6.0`, level 7 with engine `v0.8.0` and corpus `v0.7.0`; engine 0.7.x needs corpus 0.6.x or later, engine 0.8.x corpus 0.7.x or later; corpus `v0.5.0` was built against
engine `0.6.0`. The level is bound to releases: the first language change after a release
raises it by one, and it stays there until the next release (`RuleLanguage.RELEASED_LEVEL`).

## Quick start

```bash
mvn -T1C clean install
```

Artifacts are published under groupId `net.cumba` with the module's artifactId; use the
latest release (see the repository's releases page / Maven Central):

```xml
<dependency>
    <groupId>net.cumba</groupId>
    <artifactId>cumba-oss-corej-core</artifactId>
    <version><!-- latest release --></version>
</dependency>
```

To produce a report you also need a writer on the classpath — add
`cumba-oss-corej-report-json` and/or `cumba-oss-corej-report-xlsx`. Without one the
engine validates but can write nothing, and says so by name.

## The CI gate

Every static-analysis check runs by default but is **report-only**; CI flips each one to
fail-on-finding. This is the gate that must pass before a tag:

```bash
mvn -B clean install -Drevision=<version> \
    -Dmaven.compiler.failOnWarning=true -Dspotless.check=true \
    -Dpmd.failOnViolation=true -Dspotbugs.failOnError=true
```

| Property | Default | When `true` |
|---|---|---|
| `-Dspotbugs.failOnError=true` | `false` | SpotBugs findings fail the build |
| `-Dpmd.failOnViolation=true` | `false` | PMD findings fail the build |
| `-Dspotless.check=true` | `false` | Spotless switches to `check` — unformatted files fail rather than being rewritten |
| `-Dmaven.compiler.failOnWarning=true` | `false` | any javac warning fails the build |
| `-Dpitest.failOnError=true` | `false` | promotes each module's `pitest.*.target` to the effective threshold (no-op without `-P Pitest`) |

Opt-outs: `-DskipPmd`, `-DskipSpotbugs`, `-Dnullaway.disabled`. Pitest is opt-in with
`-P Pitest` / `-Dpitest.enabled=true`.

⚠ **Do not pass `-Djacoco.line.coverage=…` or `-Dpitest.mutation.threshold=…` on the
command line.** A CLI `-D` is a Maven *user* property and clobbers every module's
deliberate per-module override at once. Set the per-module property in that module's
pom instead.

## Building `main`

On `main` the version is a `-SNAPSHOT`, and so is every sibling `cumba-oss-*`
artifact it depends on. Each sibling publishes its snapshot to the Central
Portal snapshot repository on every push to its `main`. The poms deliberately
name no snapshot repository, so a clone that has not built the siblings itself
needs a settings file that adds it (the same one CI writes):

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.2.0 https://maven.apache.org/xsd/settings-1.2.0.xsd">
  <profiles>
    <profile>
      <id>central-portal-snapshots</id>
      <repositories>
        <repository>
          <id>central-portal-snapshots</id>
          <url>https://central.sonatype.com/repository/maven-snapshots/</url>
          <releases><enabled>false</enabled></releases>
          <snapshots><enabled>true</enabled></snapshots>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>central-portal-snapshots</activeProfile>
  </activeProfiles>
</settings>
```

```bash
mvn -gs central-snapshots.xml clean install
```

`-gs` replaces only the Maven installation's global settings; your
`~/.m2/settings.xml` still applies. Alternatively install the siblings locally,
in order: commons → formats → datatable → swingx-msp → corej. A release build
(a tag) never needs this: it depends on released versions from Maven Central
only. Central deletes snapshots after 90 days.

## Build conventions

- **Java 25**, `<revision>` + `flatten-maven-plugin` for CI-friendly versioning.
- **Javadoc is a build gate.** A `javadoc-no-fork` execution runs at `package` with
  `failOnError=true`. It was added after three CI failures in one day that were
  invisible to compile, tests, Spotless, PMD and SpotBugs, and surfaced only at publish
  — after a tag was spent. All three were `{@link #someLombokGeneratedGetter()}`, which
  javadoc cannot resolve because it parses source rather than post-processor output.
  Use `{@code getX()}` for Lombok-generated members.
- **NullAway** in JSpecify mode runs at `ERROR` over `net.cumba` (active unless
  `-Dnullaway.disabled`). It is the complete nullness checker for this codebase — see
  `spotbugs_project_filter.xml` for why SpotBugs' partial JSpecify support is filtered
  out rather than duplicated, and for the callee classification that must be re-run on
  every SpotBugs bump.
- **Spotless** reformats in place at `process-sources`, so `mvn install` modifies your
  working tree; CI gates with `-Dspotless.check=true` to fail rather than rewrite.
- **SpotBugs** layers `spotbugs_project_filter.xml` (always) over each module's
  `spotbugs_ignore.xml` (auto-activated when present).
- **Surefire test-CWD isolation.** The forked test JVM's working directory is pinned to
  `target/test-cwd/`, so a test resolving a relative path pollutes `target/` rather than
  the checkout. Tests needing a real root read `projectBasedir` or `repoRoot` from
  system properties Surefire sets per fork. ⚠ `cumba-oss-corej-core` overrides this back
  to `${project.basedir}` (see the comment on its own Surefire block); its tests resolve
  module-relative paths.
- **JaCoCo** enforces a per-module line-coverage minimum, `<jacoco.line.coverage>`,
  default `0.80`.

## Adding a new module

1. Create a directory under `lib/`, named exactly as the artifactId.
2. Add a `pom.xml` whose `<parent>` points at this root pom.
3. Add the directory to the top-level `<modules>` list.
4. Add a `<dependency>` for it in the parent `<dependencyManagement>`.
5. Add a `<dependency>` for it in `coverage/pom.xml` — that list *is* the aggregate
   coverage report, and the `coverage-covers-every-module` enforcer fails the build if
   you forget.
6. **Give the pom `<name>`, `<description>`, `<url>`, `<packaging>` and
   `<inceptionYear>`.** These are published to Maven Central. `<name>` is *not*
   inherited from the parent and Central rejects an artifact without one — and it fails
   at publish time, after the tag is spent.
