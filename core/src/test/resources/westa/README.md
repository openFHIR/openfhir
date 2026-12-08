# WEST-A triage — FHIRConnect mapping suite

openEHR template **WEST** (`WEST.opt`, template id `WEST`, stored as `west`) ⇄ FHIR R4, conforming to the
[WEST-A Triage Implementation Guide](https://build.fhir.org/ig/vadi2/west-a-triage-ig/)
(`west-a.triage` 0.1.0, canonical `https://vadi2.github.io/west-a-triage-ig`).

WEST-A (*West coast System for Triage – Adult*) is the emergency-department triage system of Västra
Götalandsregionen. The IG is an unofficial draft and is not published or endorsed by VGR.

## Layout

```
westa/
  WEST.opt                                   the operational template, verbatim
  west.context.yml                           context mapper (template id, archetype registry, start)
  composition/COMPOSITION.encounter.v1-westa.yml        root: one Bundle entry per archetype
  observation/OBSERVATION.news2.v1-westa.yml            NEWS2 score + 8 sub-scores
  observation/OBSERVATION.symptom_sign_screening.v1-westa-dyspnea.yml   warning symptoms
  admin_entry/ADMIN_ENTRY.triage.v0-westa.yml           triage priority
  west.flat.json                             generated fixture (every element the OPT allows)
  synthetic/*.flat.json                      hand-authored compositions, read-only
  ig/packages/*.tgz                          the IG package and its two base dependencies
```

**The loader keys on names, not files.** A model mapper is loaded only if its `metadata.name` appears
verbatim in `west.context.yml`'s `archetypes`. A missing name is skipped *silently* — the symptom is a
short Bundle, not an error. `WestABidirectionalTest` asserts exact entry counts to catch it.

## Fixtures

`west.flat.json` is generated — do not hand-edit. Regenerate after an OPT change by un-`@Ignore`ing
`WestAFixtureGenerator`, running `mvn -pl core test -Dtest=WestAFixtureGenerator`, and
committing the result. It populates everything the OPT allows (which is what makes the coverage diff
measurable) and writes three repetitions of the unbounded screening event.

`synthetic/*.flat.json` are hand-authored and **read-only**. If a test fails on them, the mapping is
wrong. Every at-code, band label and ordinal in them was verified against `WEST.opt`'s own
`term_definitions` and ordinal lists.

| Fixture | What it exercises |
|---|---|
| `deteriorating_red.flat.json` | NEWS2 total 14 / High risk, SpO₂ scale 1, two symptoms present and two absent, priority Red, offsets `+01:00` |
| `well_green_scale2.flat.json` | all-zero NEWS2 / Low risk, SpO₂ **scale 2**, no screening section at all, priority Green — the sparse path where unguarded optionals would emit url-only extensions |

## Archetype inventory

| openEHR | FHIR target | Status | Source of the decision |
|---|---|---|---|
| `COMPOSITION.encounter.v1` | `Bundle` | mapped | structural root; no ELEMENTs of its own |
| `SECTION.adhoc.v1` ×3 | — | structural | the three sections are told apart by `name/value`; they carry no data |
| `OBSERVATION.news2.v1` | `Observation` / **west-a-news2-observation** | mapped | the IG profile, element for element |
| `OBSERVATION.symptom_sign_screening.v1` ('Dyspnea') | `Observation` / project profile | mapped, no IG profile exists | gap W1 |
| `ADMIN_ENTRY.triage.v0` | `Observation` / **west-a-triage-observation** | mapped, one required slice unfillable | gap T3 |

The IG's seven **vital-sign** profiles (`west-a-respiratory-rate`, `-oxygen-saturation`,
`-blood-pressure`, `-heart-rate`, `-consciousness`, `-body-temperature`, `-supplemental-oxygen`) are
**out of scope for this template**: WEST.opt contains no `DV_QUANTITY` and no units anywhere — only the
eight NEWS2 *sub-scores* as `DV_ORDINAL`s. A score of 2 means "21–24 breaths/min", not a measurement, so
deriving a vital-sign Observation from it would invent data the template never carried. The IG's
`west-a-patient` profile is likewise unused; see P1.

## Decisions

**C1 — every code translation is a `manual`, never a `terminology` block.** The risk category (N2) and
the symptom answers (W1) are written forward by a `manual` whose `fhir` side carries the target code, and
restored on the return leg by its `openehr` side, selected by `openehrCondition` / `fhirCondition` on the
code; the triage priority (T1) works the same way, with its text mapping doing the return. The bands (N1)
keep their at-code, and a FHIR-only `manual` names the archetype as its system. The suite therefore needs
no terminology service and produces the same codes on any engine. Where the openEHR side is a DV_CODED_TEXT, the
manuals sit in a `followedBy` child rooted on `$fhirRoot` / `$openehrRoot`: placed directly on the mapping
that reaches the Coding, their return leg re-applies that mapping's FHIR path to the Coding itself and
finds nothing.

**N1 — the DV_ORDINAL symbol travels in an extension.** Each sub-score has two parts: the score
(`|ordinal`) and the symbol (`|code` + `|value`, the clinical band). The profile types
`component.value[x]` as **integer**, so the score goes there. The symbol has no home in the profile and
the score cannot reconstruct it — the relation is **not invertible** (score 3 is both `at0021` "≤8" and
`at0064` "≥25"), and a DV_ORDINAL without its symbol is invalid against the OPT. The at-code therefore
travels in `news2-sub-score-band`, an extension on each component, with the archetype as its code
system so the Coding is meaningful to a validator. Round trip is lossless. *Proposed as an IG addition.*

**N2 — clinical risk category in an extension.** `at0056` (Low / Low-medium / Medium / High) has no
element in the profile: `value[x]` is the integer total and the component slicing is closed to the eight
sub-scores. Carried in `news2-clinical-risk-category` and translated to a project CodeSystem with stable
codes (`low`, `low-medium`, `medium`, `high`) rather than at-codes. *Proposed as an IG addition.*

**T1 — the priority is coded by paired manual blocks, not a ConceptMap.** `at0002` is a `DV_TEXT` whose
template value list is English (Red/Orange/Yellow/Green); the IG's required binding wants
`west-a-triage-priority-cs` (1=Röd … 4=Grön). A ConceptMap cannot do this: a terminology
translator only ever runs on a source that already carries a `Coding`, and
`FhirInstancePopulator.populateStringType` puts a `DV_TEXT` into a `CodeableConcept` as `.text` only,
never consulting the translator — the translation would be silently dropped. So one paired `manual` per
value writes the code forward, and the text mapping restores the template's English wording on the way
back.

**T2 — the triage time comes from the composition.** The profile requires `effective[x]` (1..), but
`ADMIN_ENTRY.triage.v0` has no time element — an ADMIN_ENTRY carries no HISTORY/EVENT. The
composition's `context/start_time` is the triage time, and it is written from the **root** mapper: a
slot mapper rooted on the ADMIN_ENTRY cannot reach `$composition`.

**W1 — warning symptoms get a project profile.** The IG states that coded warning symptoms are "not
modelled yet". The four name-disambiguated repeats of `CLUSTER at0022` become one screening Observation
per event with one component per symptom, keyed by a local CodeSystem
(`west-a-warning-symptom`); the Yes/No answer is translated to the SNOMED qualifier values
`373066001`/`373067005`. The resource declares a **project** profile, not an IG one, and is excluded
from IG validation because the IG has nothing to validate it against. *Proposed as an IG addition.*

**P1 — no Patient or Encounter entries.** WEST.opt's root composition has no demographic or encounter
ELEMENTs, and `west-a-patient` requires at least one sliced Swedish identifier
(personnummer / samordningsnummer / reservnummer / LRID / GRID) that the template does not carry.
Emitting a Patient claiming that profile would be invalid; emitting one without it would add an entry
with no information. So the Observations go out without `subject`, and the integration layer supplies it
— `context.patient` on `$tofhir` fills empty `subject` references. The resulting
`Observation.subject: minimum required = 1` is an accepted validation error.

## Round-trip loss

Enforced by `WestAGeneratedCoverageTest` (`KNOWN_GAPS` / `KNOWN_CHANGED`) and
`WestASyntheticRoundTripTest`. Both fail on a *new* loss **and** on a listed entry that starts
round-tripping, so the lists cannot drift.

| What | Paths | Why |
|---|---|---|
| `\|ordinal` JSON literal | 8 | The integer returns quoted (`"3"` vs `3`). Same number, different literal — not a loss. |

Everything else round-trips, and every return leg passes `OptCompositionValidator.assertValid`.

## Traps hit

1. **A choice element's flat path is type-qualified.** `presence/coded_text_value`, not `presence`; only
   a choice of exactly `DV_CODED_TEXT | DV_TEXT` is merged into the bare path. Older `open-fhir-core`
   versions wrote the bare form on the return leg, which the SDK unmarshaller rejects; the engine now
   writes the qualified leaf.
2. **`with.type` narrows the RM type but never changes the flat path**, by design (`RmTypes` javadoc).
   It cannot be used to reach a choice leaf.
3. **A `manual` openEHR entry uses `path: "value"` for the element's own value** — that is the spelling
   `appendOpenEhrManualMappings` maps to an empty suffix. `path: ""` produces a stray `/` and writes
   nothing.
4. **A DV_TEXT element fed from a `CodeableConcept` gets `|code`/`|value`/`|terminology` pipes it has no
   room for.** Root the openEHR-side mapping on `value.as(CodeableConcept).text` so the engine takes the
   DV_TEXT branch, and write the coding from a *sibling* mapping rooted on `.coding`.
5. **An element mapping and a `manual` writing the same element both fire on the return leg**, producing
   the bare path and the pipe form together — which the unmarshaller rejects as "Could not consume
   Parts". One writer per flat path.
6. **The same at-code means different things in different archetypes.** `at0023`/`at0024` are
   "35.1-36.0"/"Alert" in NEWS2 and "Yes"/"No" in the screening archetype. Always read
   `term_definitions` scoped to the archetype.
7. **The example generator violates clinical invariants.** It fills *both* SpO₂ scales (the IG's
   `westa-obs-1` forbids it) and invents a total unrelated to the sub-scores (`westa-obs-2`). Both are
   accepted for the generated fixture only; the hand-authored compositions must satisfy them.

## Open questions

1. **The chief complaint has no source (gap T3).** `west-a-triage-observation` requires
   `component:chiefComplaint` (1..1) bound to `west-a-chief-complaint-vs` (31 codes). WEST.opt has no
   chief-complaint element — the template prunes `ADMIN_ENTRY.triage.v0`'s own `Rationale` (`at0003`)
   and `Disposition` (`at0004`). So the triage Observation **cannot be made fully IG-conformant from
   this template alone**. Does the chief complaint come from an OPT change (adding a coded element,
   ideally `at0003`), or from the integration layer? Until then it is an accepted validation error.
2. **Should the three project extensions and two CodeSystems (N1, N2, W1) be proposed to the IG?** They
   are all drafted against the IG's conventions and would make the suite fully conformant with no
   project namespace at all. The IG's own scope note already lists coded warning symptoms as future work.
3. **Is `|ordinal` or the band the consumer's primary value?** The suite carries both, so this changes
   nothing today — but if a consumer reads only `component.valueInteger`, the band extension is the only
   place the clinical meaning lives.
4. **Which SpO₂ scale does WEST-A use in practice?** The OPT allows both and the IG forbids both at
   once. The synthetic fixtures cover each separately; a deployment-level rule may be wanted.

## Running

```bash
mvn -pl core test -Dtest='WestA*'          # the suite (14 tests)
mvn -pl core test -Dtest=WestAProfileValidationTest   # IG conformance only
mvn -pl core test -Dtest='WestA*' -DdumpBundle=1      # print both legs
```
