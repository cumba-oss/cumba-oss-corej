# The dummy MedDRA distribution — synthetic, the source of `dictionaries/meddra.json`

These `*.asc` files are a **synthetic** MedDRA `MedAscii` distribution (MedDRA is licensed; no file here is
MedDRA data). They hold the terms the engine's dummy dictionary always carried — Headache, Nausea, Diarrhoea and
their HLT / HLGT / SOC — plus the HLT *Diarrhoea (excl infective)* and the PT *Cerebrovascular accident*, which a
converted file needs so that every PT has an HLT and the CNS HLT / HLGT keep a primary path. The codes are
illustrative and were not checked against a MedDRA release.

This module's `dictionaries/meddra.json` is **the `MedDraConverter` output of this directory** (plus the
`type` and `house_format` 2 header fields the installer writes; no `version`), never hand-written
(`PLAN-meddra-code-term-pairs`: a hand-written `decodes` section would be a shape the converter may not write).
`DummyMeddraFixtureTest` fails when the two disagree. To change the dummy, edit these files and regenerate:

```bash
mvn -o test -pl lib/<the core module> -Dtest=DummyMeddraFixtureTest -Dcorej.regenerateDummyMeddra=true
```
