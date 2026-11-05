# The dummy MedDRA distribution — synthetic, the source of `dictionaries/meddra.json`

These `*.asc` files are a **synthetic** MedDRA `MedAscii` distribution (MedDRA is licensed; no file here is
MedDRA data). They hold the terms the engine's dummy dictionary always carried — Headache, Nausea, Diarrhoea and
their HLT / HLGT / SOC — plus the HLT *Diarrhoea (excl infective)* and the PT *Cerebrovascular accident*, which a
converted file needs so that every PT has an HLT and the CNS HLT / HLGT keep a primary path. The codes are
illustrative and were not checked against a MedDRA release.

Two **non-self LLTs** (`PLAN-engine-corpus-unowned-gaps` UG-5, house format 3: each LLT under its one PT), so a
converter that wrote an LLT under itself is told apart (every other LLT here is its own PT):

| LLT code | LLT | its PT | why |
|---|---|---|---|
| `10043269` | Tension headache | `10019211` Headache | a plain non-self LLT |
| `10045356` | Upset stomach | `10028813` Nausea | the **cross-level name**: `Upset stomach` is also the PT `10045357`, which has no self-LLT |

The PT `10045357 Upset stomach` (primary path Nausea and vomiting symptoms / Gastrointestinal signs and symptoms /
Gastrointestinal disorders) exists only to carry that name at the PT level. ⚠ Deliberately not a MedDRA shape — every
real PT has its self-LLT and MedDRA's LLT names are unique — and built as `MedDraMiniDistribution`'s PT `Gamma` is: an
LLT-level read must not be confused with a PT-level read of the same string.

This module's `dictionaries/meddra.json` is **the `MedDraConverter` output of this directory** (plus the
`type` and `house_format` 3 header fields the installer writes; no `version`), never hand-written
(`PLAN-meddra-code-term-pairs`: a hand-written `decodes` section would be a shape the converter may not write).
`DummyMeddraFixtureTest` fails when the two disagree. To change the dummy, edit these files and regenerate:

```bash
mvn -o test -pl lib/<the core module> -Dtest=DummyMeddraFixtureTest -Dcorej.regenerateDummyMeddra=true
```
