# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and this project adheres to [Semantic Versioning](https://semver.org/).

---

## Unreleased
### Added
- `/openfhir/toaql`: the patient can be named by `subject` (`{"id": "...", "namespace": "..."}`, namespace optional)
  instead of `ehrId`. The AQLs are then scoped by `e/ehr_status/subject/external_ref/id/value = '<id>'` (and
  `AND e/ehr_status/subject/external_ref/namespace = '<namespace>'`) in place of the `e/ehr_id/value` condition
- The bootstrap run's outcome vocabulary gained `IGNORED`, for a scan that skips a file which turns out not to
  be engine state: it appears in the run's file list and is counted in the summary's own `ignored` counter,
  separate from `failed`.
- FHIRConnect: a mapping's `terminology` block takes `failurePolicy`, `fail` or `passthrough`: what the mapping
  asks for when the terminology server it names can't be asked (fail, or keep the code untranslated). In a
  mapping's block the model schema refuses any other value, and the key when `type` is not `remote`; a model
  mapper's own `terminology` block is not checked by the schema. The key is for a terminology translator that
  asks a server; this engine's own translator does not, so here it changes nothing. The `terminology` block is
  not part of the FHIRConnect spec yet (SevKohler/FHIRconnect-spec#80)

### Changed
- Docker images get an `:X.Y` tag that follows the newest patch release of the line, and carry an SBOM and a
  provenance attestation. `:latest` now only moves to the newest release, so a patch of an older line no longer
  moves it backwards. Every GitHub Release has a CycloneDX SBOM (`bom.json`) attached
- to openEHR: a FHIR `Coding.version` is now written whole, in the openEHR TERMINOLOGY_ID lexical form
  `name(version)`. A SNOMED version URI is no longer cut down to its date, which lost the edition:
  `http://snomed.info/sct/900000000000207008/version/20230731` gives
  `http://snomed.info/sct(http://snomed.info/sct/900000000000207008/version/20230731)`, not
  `http://snomed.info/sct (20230731)`. To FHIR, `Coding.version` is therefore the same URI again. Compositions
  stored by earlier versions (spaced form, date only) still map. AQL or other queries that match
  `terminology_id/value` against the old form need updating
- a context mapper's `metadata.name` must be unique within a tenant, as the FHIRConnect spec requires. Creating a
  root context, or renaming any context on update, to a name another context mapper already has is now refused
  with `400` (`A context mapper with the name '<name>' already exists.`); sub-context creates were already checked.
  Names that differ only in case or in spaces versus underscores (`Problem List`, `problem_list`) count as the same,
  as a `slotContext` cannot tell them apart. **May break loading mappings that worked before:**
  - an existing database is unaffected: contexts already stored under a shared name stay, and stay updatable
  - a fresh database, a new tenant, or a purge followed by a new bootstrap refuses the second context of such a
    pair. On bootstrap that file is logged as failed, startup goes on, and it fails again on every restart. The
    file order is not defined, so which one of the pair is kept can differ between deployments. In the mapping
    library, `KDS/person` and `KDS/person_pseudo` are both named `KDS_Person.context`: rename one
  - like the template check, it is not enforced against concurrent writes from several nodes
- to openEHR: a FHIR CodeableConcept's first `coding.display` is now written as `DV_CODED_TEXT`
  `defining_code/preferred_term`, as the FHIRConnect spec pairs them; `text` still goes to `value`
  - in a Composition only: the flat format has no place for it
  - a code the terminology translation replaces takes the target's display, or none
  - a later mapping that writes another code to the element drops the term; a term that cannot be set is reported as
    a warning issue
  - to FHIR is unchanged: `coding.display` is still the `value`, and `preferred_term` is not read
- A model mapper or extension that a context mapper (or one of its sub-contexts) lists under `archetypes` or
  `extensions` but that is not uploaded is still left out of the mapping, but no longer silently: each mapping
  that uses the context reports a `warning` / `incomplete` issue naming the context and the missing name (subject
  to `openfhir.operations.outcome-verbosity`). `$toopenehr` returns it in its `outcome` parameter; `$tofhir`
  returns it in the Bundle's OperationOutcome, which it adds for R4 Bundles only, as for all its issues. A context
  none of whose archetypes, or none of whose listed extensions, exist still fails as before
- For code that extends the engine, because neither reports the issues above:
  `ProdDefaultOpenFhirMappingContext.initMappingCache(FhirConnectContext)` is now `protected`, and
  `prepareJoinedModels(Context)` is removed (use `loadJoinedModels(FhirConnectContext)`). Call
  `initMappingCache(FhirConnectContext, MappingIssueCollector)` instead; it rejects a `null` collector. A subclass
  that overrides or calls the one-argument method still compiles
- **May break mappings that worked before.** openEHR paths are resolved child by child: each step must be a child
  of the node before it (the first one of the archetype root or, for `$composition/...`, of the composition). A step
  with a node predicate (`items[at0004]`) no longer matches a deeper descendant or a same-named node elsewhere in the
  template. A path that skips a level now resolves to nothing, where it used to resolve, sometimes to the wrong node.
  The mapping is skipped, with the warning (logged and returned as a mapping issue)
  `Mapping '<name>' of model mapper '<model>': openEHR path '<path>' does not exist in the template ('<step>' not
  found); the mapping is skipped.` For example, in the FHIRConnect mapping library's `KDS_medikationseintrag.yml`
  (line 62), `medicationReferenceKds` under the top-level `$reference` is
  `data[at0003]/items[openEHR-EHR-CLUSTER.medication.v2]`, so the contained Medication is no longer produced; and
  `items[at0142]`, `items[at0150]` and `items[at0003]`, which the template has only inside a nested
  `CLUSTER.medication.v2`, are skipped where a mapping writes them directly under the outer one. Fix: write every
  step from the archetype root, here `data[at0001]/events[at0002]/data[at0003]/items[...]`, and every nested
  cluster. Bare RM attributes the template does not model (`null_flavour`, `links`, ...) still resolve
- An openEHR condition (of a mapping or of the preprocessor) whose path is not in the template is no longer evaluated
  against the root's own value:
  - a `targetAttribute` the template doesn't have is left out of the condition, with the warning
    `openEHR condition path '<path>' does not exist in the template ...; the condition is evaluated without it.` No
    composition of the template can hold it, so the outcome is the same; with none left, `empty` holds and
    `not empty` and `one of` do not
  - a `targetRoot` the template doesn't have skips the mapping the condition guards (for a preprocessor condition,
    every mapping of the model mapper), with a warning like the one above
- `Quantity.system` maps to `DV_QUANTITY.units_system` and back, as the FHIRConnect spec pairs them, UCUM
  included, also for Range bounds and the `dosageQuantityToRange` and `ratio_to_dosage*` mappings. Before, it was
  dropped, so a unit from another system (EDQM, SNOMED CT) came back from openEHR labelled as UCUM. A unit the
  terminology translates takes the translation's system. To FHIR, UCUM is still filled in when `units_system` is
  absent, now also for Range bounds, so a Quantity sent with no system gains `units_system` UCUM on its next trip
  to openEHR. `ratio_to_dv_quantity`, and `ratio_to_dosage*` without a duration, still give UCUM, as their
  combined unit has no single system
- to FHIR: the unit translator gets the unit's `units_system` instead of always UCUM, so a translator that
  matches units by system looks a unit from another system up in that system
- to openEHR: the `ratio_to_dosage` and `ratio_to_dosage_action` mapping codes (R4 only) write the administration
  rate in a unit the template allows (any unit when it does not constrain them), instead of only `l/h`, `ml/h`,
  `ml/s` or `ml/min`. A rate in another unit is converted by UCUM (`mL/min` to `ml/h`); the rate's unit is no
  longer lowercased. A rate that cannot be converted, has no unit, or whose element the template lacks is not
  written, and is now reported as a warning instead of being dropped silently
- For code that extends the engine: `ToOpenEhrMappingEngine.mapToOpenEhr` has one signature, which takes the
  request's `WebTemplate` and a `CodedTextPreferredTerms`. The overloads without them are removed; mapping codes
  given no template check nothing against it. `DosageCustomMappings` implements only the
  `applyFhirToOpenEhrMapping` that takes a `MappingIssueCollector` and a `WebTemplate`: called without them, it
  now writes nothing and returns `false`
- For code that extends the engine, to FHIR the same way: `ToFhirMappingEngine.mapToFhir` has one signature, which
  takes the collector, the id seed and the request's `WebTemplate`, and `handleMappingIterations` takes the
  `WebTemplate` too. The overloads without them are removed. `DosageCustomMappings` implements only the
  `applyOpenEhrToFhirMapping` that takes a `MappingIssueCollector` and a `WebTemplate`: called without them, it
  now returns `null`
- For code that extends the engine: `MixedSubjectBundleGuard.check` takes the Bundle's `FhirContext` as its first
  argument, and a Bundle of any FHIR version
- to FHIR: resource ids are deterministic (FHIRConnect ID-Management). Exporting the same Composition again with
  the same mappings and template gives every resource the engine creates the same `id` and `fullUrl`
  (`urn:uuid:<id>`); top-level resources and resources moved out of a reference into their own entry now get an
  `id`. Ids derive from the `uid` without its version, so a new version of a Composition keeps them. Changing a
  mapper, a mapping or the template can move ids. They also follow positions among repeats: when a new version adds
  or removes a repeated element (an event, say), the later resources of the same mapping take over their
  neighbours' ids, so an update by id can land on another element's resource. An `id` set by a mapping is kept on
  top-level resources and Bundle entries, but not, as before, on a resource behind a reference. A Composition given
  twice in one request, as one version or two, gets other ids the second time. Without a `uid`, or for content-item
  input, top-level resources get no `id`, as before, and the others a random one. `Bundle.identifier`,
  `Bundle.timestamp`, `Provenance` and `OperationOutcome` still change on every call

### Fixed
- a file of the bootstrap directory that the validation refuses now has the reasons in the run's summary and
  log, which only said which check had refused it. The engine log line for a model mapper refused by the semantic
  check has them too
- a model mapper whose mapping-level `terminology` names a `server` is no longer refused on upload: the model
  schema did not know the key (`object instance has properties which are not allowed by the schema: ["server"]`)
- to FHIR: in a list of more than ten items, an item could take a later item's values (the 2nd those of the 11th to
  20th), and an `openehrCondition` that held for one item let those later items through as well (#198)
- openEHR and FHIR elements whose name starts with another element's name are no longer taken for it:
  - to FHIR: an `openehrCondition` on `status` (`empty`, `not empty`) also looked at `status_reason`, and data next to
    the narrowed node was dropped if its name started with that node's (`diagnose_extra` next to `diagnose`)
  - `$toaql`: a param on `status` also matched mappings and conditions on `statusReason`. `DiagnosticReport?conclusion`
    no longer finds a mapping on `conclusion`: FHIR defines that param on `conclusionCode`
- to openEHR: a mapping to a node beside the repeating node a model is split by (below an ancestor they share, or with
  a name that starts with the repeating node's) was written to the repeating node instead. It now goes to its own
  node, and if that repeats, each item gets its own occurrence
- Bootstrapping a model mapper, context mapper or operational template file that had moved or been renamed
  inside the bootstrap directory failed with "… already exists". Its ledger row is now found through the
  entity's natural key and migrated to the new path, so the move no longer collides on create
- A relative openEHR path written with a leading `/` (`/items[...]`, `$reference/items[...]`), or a parent or
  condition `targetRoot` ending in `/`, is joined to its parent with a single `/`. The full path, as used in
  generated AQL and in warnings, no longer contains `//`
- the `ratio_to_dosage` and `ratio_to_dosage_action` mapping codes used the KDS (German) flat ids
  `verabreichungsrate`, `verabreichungsdauer` and `dosis` for the administration rate, duration and dose (the dose
  only to FHIR). In any other template (e.g. one naming them `administration_rate`, `administration_duration`), a
  FHIR `rateRatio` made the whole composition fail ("Could not consume Parts"). They are now found by their archetype
  node ids (`at0134`, `at0102`, `at0144`) in the template; a rate or duration whose element (or dosage cluster) the
  template lacks is not written, with a warning (#190)
- to FHIR: a `DV_DATE` mapped to a FHIR `dateTime` element (`onsetDateTime`, `effectiveDateTime`, ...) was silently
  dropped, on every FHIR version. It is now written as a day-precision dateTime (`2020-05-14`), with no time of day
  or offset added
- to openEHR: a coded value on a choice element (e.g. `DV_CODED_TEXT | DV_TEXT | DV_BOOLEAN`) was written to the
  element's own path (`…/presence|code`), which the composition could not be built from. It is now written to the
  `coded_text_value` leaf, and a CodeableConcept carrying only text to `text_value` (dropped if the choice offers
  no `DV_TEXT`). Elements that are exactly `DV_CODED_TEXT | DV_TEXT` are unchanged (`|code`, `|other`)
- to FHIR: Bundle entries the engine created itself had an illegal resource id (`#<uuid>`) and either the same
  value as `fullUrl` or no `fullUrl` at all, which the HL7 validator rejects. The `#` is now stripped and `fullUrl`
  is set to `urn:uuid:<id>`, on every FHIR version and every Bundle type, `transaction` and `batch` included. The
  `Provenance.target` that `$tofhir` writes for such an entry follows it to `urn:uuid:<id>`
- to FHIR: with contained resources moved to their own entries, one resource behind two references (the same
  Patient as `subject` and `performer`, say) became two entries under one `fullUrl`, and the second reference read
  `Patient/urn:uuid:…`. It is now one entry, and both references point at it
- to openEHR: a reference to another entry of the input Bundle is also found by the entry's `fullUrl`, not only by
  the resource's id
- the Docker image builds again: its build stage is back on Java 21, after an automated bump to Java 26 broke
  compilation. Dependabot no longer proposes Java version changes for the base images
- to openEHR: a FHIR Reference with no `reference` mapped to a party or participation, e.g. the actor of an empty
  `Procedure.performer` or one with only a `display`, wrote `|id_scheme` and `|id_namespace` without an `|id`, which
  the composition could not be built from. Now nothing is written for an empty Reference, only `|name` for a
  display-only one, and for a party with a logical `identifier` that identifier as `|id`
- to openEHR: a SNOMED `Coding.version` that names only the edition (`http://snomed.info/sct/900000000000207008`,
  no `/version/<date>`) was garbled in the terminology id (`nomed.info/sct/…`). It is now kept whole
- FHIRPath could not be evaluated on R5 (`HAPI-1758: Unable to find classpath resource`), which failed every R5 to
  openEHR mapping in the engine, and openEHR to R5 for a mapping with a `fhirCondition`. The R5 core package is now
  included, which makes the engine about 24 MB larger; it is loaded on a node's first R5 mapping, which is therefore
  slower (#189)
- to openEHR: `$toopenehr` and `/openfhir/toopenehr` failed with a `ClassCastException` for every context on STU3,
  R4B or R5. The input is now read on the context's `spec.version` (#188)
  - without a `templateId`, each context is tried on its own version, and one whose version cannot read the input is
    skipped. If then no context matches, the error says why those were skipped; if a context without a profile takes
    the input, a warning does. If there is an R4B or R5 context, a node's first such call loads the definitions of
    that version, even for R4 input
  - on those versions too, references between the Bundle's entries are resolved, a Bundle of more than one subject
    is reported, and a primitive with only a `data-absent-reason` becomes a null flavour
- FHIRPath on R4B failed for every cast to a FHIR type, such as `as(Quantity)` (`HAPI-2154: The type FHIR.Quantity is
  not valid`), as the R4B StructureDefinitions were missing. They are now included, which makes the engine about 4 MB
  larger, and loaded on a node's first R4B mapping (#188)
- `resolve()` found nothing on STU3, so a mapping that follows a reference was dropped without a warning (#188)
- a `fhirCondition` with the operator `type` failed the mapping with a `ClassCastException` on STU3, R4B and R5, in
  both directions, and let every type through for an element behind a reference (`resolve()`). On STU3 it let every
  type through for any other element too, so a mapping that ran there despite its condition is now skipped (#188)

### Security
- added `SECURITY.md`: how to report a vulnerability, the supported versions and the release policy. From 3.1.0 on,
  patch releases contain only fixes
- the Docker image's base images are pinned by digest and updated through reviewed PRs, and the images of the
  supported lines are scanned for vulnerabilities weekly

## [3.0.9] - 2026-12-23
### Security
- Docker image: Ubuntu's published updates (security and bug fixes) are now installed when the image is built, instead
  of waiting for the next rebuild of `eclipse-temurin:21-jre`. This fixes the `glibc` (CVE-2026-136270) and `shadow`
  (CVE-2026-150246) local privilege escalations, and the medium and low severity CVEs in `krb5`, `curl`, `openssl` and
  other system packages. An image is only published after it has started successfully on both platforms
- Docker image: `/usr/bin/pebble`, a service manager that comes with the Ubuntu base image and that the engine never
  used, is removed, and with it the CVEs of the Go runtime it contains
- These bundled libraries are upgraded to fix known CVEs, none of them exploitable through the engine:
  - `tomcat` 10.1.63 (CVE-2026-118028)
  - `guava` 33.8.0 (CVE-2026-102554)
  - `json` 20261213 (CVE-2026-59171)
  - `opentelemetry-api` 1.69.1 (CVE-2026-45292, CVE-2026-118259)
  - `commons-lang3` 3.22.0 (CVE-2025-48924)
  - `log4j-api` 2.25.6 (CVE-2026-49844)
  - `rhino` 1.7.15.1 (CVE-2025-66453)

  A project that builds on the engine's artifacts does not get these upgrades: it sets the versions itself

## [3.0.8] - 2026-11-30
### Security
- Jackson moved from 2.19.4 to 2.18.12, fixing CVE-2026-54512 and CVE-2026-54513 (polymorphic typing bypass to code
  execution) and the denial-of-service CVE-2026-68494, CVE-2026-68497, CVE-2026-89407, CVE-2026-89425, CVE-2026-91776
  and CVE-2026-91777. The 2.19 line has no fixed release, and 2.20+ is incompatible with Archie. A project that builds on
  the engine's artifacts and manages Jackson itself (any Spring Boot project) sets `jackson-bom.version` to 2.18.12

## [3.0.7] - 2026-11-30
### Security
- `plexus-utils`, bundled through the database migration library, upgraded from 3.2.0 to 3.6.4, fixing CVE-2025-67030
  (directory traversal when extracting an archive). The engine never used the affected code. A project that builds on
  the engine's artifacts gets 3.6.4 too

## [3.0.6] - 2026-11-27
### Security
- the PostgreSQL JDBC driver (42.7.11, CVE-2026-54291) is no longer bundled. The engine never used it: it stores its
  data in MongoDB only. A project that builds on the engine's artifacts and connects to PostgreSQL declares
  `org.postgresql:postgresql` itself

## [3.0.5] - 2026-11-27
### Security
- Docker image: runtime base image `eclipse-temurin:21-jre` updated to its current rebuild, fixing CVE-2026-109518
  (`apt`: remote code execution via hard-link reuse on download retries) and the `libpcre2-8-0` CVEs. On `linux/amd64`
  it also fixes the `libc6` CVEs; the upstream `linux/arm64` image does not carry that update yet

## [3.0.4] - 2026-11-01
### Security
- embedded Tomcat upgraded from 10.1.55 to 10.1.61, fixing the critical CVE-2026-65182 (security constraint bypass),
  CVE-2026-65637 (HTTP/2 strict SNI bypass), CVE-2026-65905 (DIGEST authentication replay) and CVE-2026-68525 (FORM
  authentication bypass)

## [3.0.3] - 2026-10-26
### Added
- sub-contexts (FHIRconnect-spec PR #100): a mapping may carry `slotContext: <context name>` where
  `slotArchetype` is used today. The engine enters that context mapper and maps from its `start` with
  that context's own `archetypes` and `extensions`, into the parent composition. A context mapper
  lists the sub-contexts it uses under `context.contexts`, and a sub-context is marked with
  `context.scope: sub` (default `root`). This lets several template nodes of the same archetype (e.g.
  the IPS `SECTION.adhoc.v1` sections) each have their own extensions
  - a `scope: sub` context is never picked as the context of a request (by template id or profile) and
    is exempt from the one-context-per-template rule; its `metadata.name` must be unique instead
  - rejected on upload: `slotArchetype` together with `slotContext`, a `slotContext` not listed under
    `contexts`, cyclic `contexts`, and `slotContext` with `openehr: $reference`. Not validated yet:
    the spec's *template mismatch* and *start archetype mismatch* checks. A root context entered via
    `slotContext` (composition slot skipped) is not supported
- `$tofhir` / `$toopenehr`: problems in the model mappers that were only written to the server log are now
  also returned as `warning` issues (code `incomplete`) in the `OperationOutcome` of each request, once per
  request: a slot whose archetype has no model mapper, a `slotContext` that is undeclared or whose start
  archetype has no model mapper, a mapping declaring both `slotArchetype` and `slotContext`, a model
  mapper without mappings, and a preprocessor hierarchy path that cannot be resolved against the template
- `$toopenehr` takes an optional `ehr_id` query parameter, and `/openfhir/tofhir` and `/openfhir/toopenehr`
  an optional `ehrId` one, naming the EHR the composition belongs to. It is passed to the mapping as part of
  its call context, which `OpenFhirEngine.toOpenEhr` and `OpenFhirEngine.toFhir` now also accept
- `MappingListenerInterface`, an extension point the engine calls around every mapping, in both directions
  and from every endpoint, with a `MappingEvent` describing it: `beforeMapping` once the context mapper and
  template are resolved, before any mapping work (throwing refuses the mapping), and `afterMapping` after a
  successful mapping. Any number of listeners can be registered as beans; none are by default

### Changed
- `$toaql`: a mapping on a whole data value now compares the attribute its type is compared by, through the
  element's `value`: `…/value/magnitude = 500` for a quantity or count (was `…/value = 500`),
  `…/value/defining_code/code_string = '…'` for a coded text, since a FHIR token search names a code (was its text,
  `…/value/value`; a manual mapping's fixed value still compares the text), `…/value/value` for a text, date, time or
  boolean (was `…/value`), `…/value/id` for an identifier and `…/value/numerator` for a proportion. A node that is a
  data value itself (`context/start_time`, `ism_transition/current_state`) has the attribute directly. A param whose
  mappings address no data value (an EVENT, a CLUSTER, a participation …) is left out of the AQL with a `WARNING` in
  `unhandledParams`, instead of producing a condition no composition matches

### Fixed
- `$toaql`: a condition on a mapping below another mapping of the same model (the children of a `manual`, a
  `followedBy`) appeared twice in the WHERE, and such a child was matched even when its parent's `fhirCondition`
  ruled it out
- `$toaql`: a param mapped in a model slotted into an entry (a CLUSTER in an EVALUATION) produced
  `CONTAINS CLUSTER h [<entry archetype>]`; the entry AQL now contains the entry the condition's path starts from
  (`CONTAINS EVALUATION h [openEHR-EHR-EVALUATION.adverse_reaction_risk.v2]`)
- an openEHR path ending in a flat pipe attribute written onto the node without a slash (`…/items[at0004]|code`)
  lost the attribute; it now maps like `…/items[at0004]/|code`
- a freshly started engine hit by many concurrent `$tofhir` requests (regression in 3.0.2) could run out of
  memory and stop responding until restarted: every request thread parsed all FHIR R4 StructureDefinitions
  for itself. They are now parsed once, during startup, which takes a few seconds longer
- concurrent `$tofhir` / `$toopenehr` requests could corrupt each other's dates: a date or date-time could be
  written with another request's value, or the request failed with HTTP 500 (`NumberFormatException`).
  Single requests were not affected
- `$tofhir`: a mapping pinning one attribute of a coded text (`…/defining_code/code_string`,
  `…/defining_code/terminology_id`, `…/|code`, `…/|value`) wrote nothing to FHIR; it now reads that attribute
- `$tofhir`: text mapped onto a FHIR decimal, date, uri or other non-string primitive is now parsed into that
  type instead of being set as a raw string
- updating an operational template no longer resets its creation date (`created`), and now sets `updated`;
  `POST /opt` and `PUT /opt/{id}` return both, which they used to answer as `null`
- `$tofhir`: an `openehrCondition` with operator `one of` on the `value` of a `DV_TEXT` never matched,
  because a `DV_TEXT` has no `|value` attribute in flat format (its value sits on the node itself);
  the mapping was silently skipped. The condition now reads the node's value
- an openEHR path that addresses an archetype node (e.g. `items[at0004]`) which is not in the template
  below its parent no longer resolves to a same-named node elsewhere in the template (which produced a
  bogus flat path, e.g. `…/problem_diagnosis_qualifier/specific_time`). Such a mapping, together with its
  children, is now skipped in both directions. A warning naming the mapping, the path and the missing
  segment is logged and returned in the `OperationOutcome` of every `$tofhir` / `$toopenehr` request that
  uses the model mapper. A model mapper that only worked because a wrong path happened to resolve to
  another node has to be corrected
  - the mappings generated from a `manual` block's `fhir` entries now sit on their parent's openEHR path
    instead of repeating the parent's relative path below it
- FHIRPath casts in `with.fhir` now work however the type is spelled, in both directions: the FHIR spelling
  (`as(string)`, `as(dateTime)`), any other capitalisation (`as(String)`), `as(FHIR.string)`, the legacy
  `as(StringType)` and `as(System.String)` (read as FHIR `string`). The same applies to `ofType(...)` in
  FHIR → openEHR
  - `$tofhir`: a lowercase primitive cast built nothing, without an error, and `as(FHIR.string)` failed the
    request
  - `$toopenehr`: a mapping cast to a HAPI class name (`as(DateTimeType)`, `ofType(DateTimeType)`) was skipped
    with a warning; it is now mapped, so such model mappers produce values they did not before
  - `$tofhir`: a cast to a type that does not exist in the FHIR version (`as(foo)`) is logged as a warning
    naming the mapping and the path, and nothing is built for that mapping; before, it logged an error and
    could also drop the mappings next to it

## [3.0.2] - 2026-10-03
### Added
- `$tofhir`: a `fhirCondition` whose `targetRoot` is the mapped CodeableConcept's `coding` (or the
  mapped Coding itself) now selects which of a `DV_CODED_TEXT`'s codings — its own code and its
  TERM_MAPPING targets (`_mapping:N/target`) — are written, with the same `one of` / `not of`
  condition that already filters codings in the `$toopenehr` direction. It used to be a no-op
  outbound. The condition is matched after terminology translation, so the criteria are FHIR
  systems (e.g. `http://snomed.info/sct` after a `"*"` passthrough ConceptMap); a `Coding`, `code`
  or `Identifier` target takes the first surviving coding. It is a selection, not a gate: when no
  coding satisfies the condition the codings are written unchanged, so existing mappings whose
  condition describes a value a child `manual` writes later keep working
- a runtime failure inside a single mapping no longer fails the whole `$tofhir` / `$toopenehr` request
  as an opaque 500 (issue #120): it is reported as an `OperationOutcome` issue of severity `error`
  naming the model mapper, archetype, mapping and the openEHR/FHIR paths being processed, the
  remaining mappings still run and the partial result is returned. The issue `code` tells the two
  cases apart: `processing` / `structure` when the cause is caller-correctable (the message is
  echoed, as before), `exception` for an engine fault, where the diagnostics carry a reference id and
  the exception detail stays in the engine log (logged once, with the stack, at the point of failure)
- `openfhir.operations.outcome-verbosity` (env `OPENFHIR_OPERATIONS_OUTCOME_VERBOSITY`) controls what the
  `$tofhir` / `$toopenehr` `OperationOutcome` carries: `all` (default, errors and warnings), `errors`
  (failed mappings only) or `none` (no `OperationOutcome` at all). Issues below the level are never
  collected, so the response stays small for inputs that skip many elements; the engine log is
  unaffected

### Changed
- callers that do not pass an issue collector (the legacy `/openfhir/*` endpoints, direct engine use)
  fail fast on the first failed mapping with a `MappingExecutionException` carrying the same
  descriptive message; the legacy endpoints return it as their usual 400 text body
- `$toopenehr` failures inside custom mapping code (`mappingCode`) are no longer swallowed and only
  logged; they are reported like any other mapping failure, and a mapping code that is not
  registered or declines to map is reported as a warning
- `$tofhir` nested (`followedBy` / `reference` / `slotArchetype`) mappings now report their warnings;
  they used to be collected into a throwaway collector and lost
- a FHIRPath expression in a model mapping that cannot be evaluated in the `$toopenehr` direction
  (unknown function, malformed condition path, unresolvable `resolve()`) is reported as a `warning`
  / `incomplete` issue naming the mapping, the expression and the FHIRPath engine's message, instead
  of only a log line; the mapping is skipped as before
- the `$toopenehr` "matched the mapping criteria but nothing could be mapped" warning is now raised
  only when a mapping found no data at its FHIR path or its data produced no openEHR value, and it
  names those mappings with their FHIR paths, the model mapper and archetype, and quotes the FHIR
  JSON of the element they were evaluated on (truncated at 2000 characters). It is no longer raised
  for an element a mapping was never meant to match: a slot or reference mapping whose target
  mapper's preprocessor condition, resource type or filtering condition rejected it, or a manual
  FHIR-value mapping that has nothing to write towards openEHR. A Bundle fanned out over several
  slot mappings therefore no longer yields one warning per slot per entry, and a nested miss is
  reported once, by the innermost walk, instead of once per level. The "no CustomMapping
  registered" warning names its mapping
- the Newman e2e collection exercises the mappings through `$tofhir` / `$toopenehr` instead of the
  legacy `/openfhir/tofhir` / `/openfhir/toopenehr` endpoints, and covers the per-mapping error and
  FHIRPath-warning issues above

### Fixed
- `$tofhir`: a TERM_MAPPING target whose `target|terminology` carries a version
  (`http://snomed.info/sct@20240101`) now yields a coding with that `version`, as the element's own
  code already did; the version was parsed and dropped
- `$toopenehr`: the additional codings of a CodeableConcept are written as TERM_MAPPINGs under the
  flat key `_mapping:N|match`; the engine wrote `_mapping:N/match`, which the flat format does not
  know, so the resulting TERM_MAPPINGs came out with `match: "?"` (unknown). They now carry the
  `match: "="` (equivalent) the engine always intended — check any consumer that keyed on `?`
- a terminology translation of a coding no longer loses the coding's display when the translation
  keeps the code and rewrites only the system (a ConceptMap `"*"` element, the idiom for open code
  sets such as ATC or ICD-10): the populators now hand the source display to the terminology
  translator, and `TerminologyTranslatorInterface` gained `default` overloads of `translateToFhir` /
  `translateToOpenEhr` that take it. A translator that does not use the display keeps working
  unchanged; one that does (the enterprise ConceptMap service) returns it, so `$tofhir` keeps
  `coding.display` and the openEHR return leg keeps `|value` instead of writing the code into it
- `$toopenehr` of a FHIR enumeration (a `code` element such as `MedicationAdministration.status`) into a
  `DV_CODED_TEXT` / `CODE_PHRASE` now takes `|value` from the display the terminology translation
  returns (an inline mapping's or a ConceptMap target's), so an ISM state mapped `completed -> 532`
  comes out as `|code: 532`, `|value: completed` instead of `|value: 532`. When the translation names
  no display, `|value` falls back to the translated **code**, and only to the enumeration's own value
  when nothing was translated at all — a mapping of `permit -> at0035` that declares no term still
  yields `|value: at0035`, never the untranslated FHIR token
- a bare resource posted to `$toopenehr` (not wrapped in a Bundle) now maps as documented when its type
  matches the one the start archetype's model mapper generates, instead of returning an empty
  Composition (issue #118); previously this only worked for mappers without a
  `preprocessor.fhirCondition` — mappers that declared one evaluated a Bundle-rooted path that matched
  nothing in a bare resource. A bare resource of a type the mapper does not generate is reported as
  nothing-mapped rather than silently mapped as if it were the expected type. The Newman e2e
  collection now posts the same Observation both bare and wrapped in a Bundle and asserts the two map
  identically.
- unhandled runtime exceptions on the mapping endpoints are now diagnosable responses (issue #119):
  - a template referenced by a Context mapper but never uploaded returns 400 naming the template,
    instead of a 500 `NullPointerException` from the SDK's OPT parser; the existing
    `webTemplate == null` guard was unreachable, because the parser dereferences its argument in its
    constructor
  - a stored operational template that no longer parses is reported separately, as a 500 naming it
  - input containing none of the resource type the template starts from (e.g. a lab report mapping
    given an `Observation` but no `DiagnosticReport`) is reported as a warning with an empty result,
    instead of `Index 0 out of bounds for length 0`
  - a non-repeating hierarchy node no longer fails with `Range [0, -1) out of bounds`;
    `replaceLastIndexOf` leaves the string untouched when the target is absent, and a hierarchy path
    that doesn't resolve against the uploaded template is now warned about at helper-construction time
  - a model mapping without the optional `with.fhir` no longer throws an NPE in the `$tofhir`
    direction, matching the guard the `$toopenehr` direction already had
  - unexpected errors no longer echo internal exception text back to the caller; the response carries
    a reference id and the detail stays in the log
- an `openehrCondition` can now narrow on an attribute of an RM data value (`DV_*`) that the flat format
  represents as a pipe attribute, written as the RM path the same way a `DV_CODED_TEXT` is narrowed on
  `defining_code/code_string`. This covers `DV_IDENTIFIER` (`targetAttribute: "type"`, `"issuer"`,
  `"id"`, `"assigner"`), `DV_QUANTITY` and the other quantified types (`"magnitude"`, `"units"`,
  `"precision"`, `"numerator"`, `"denominator"`), `CODE_PHRASE` (`"code_string"`, `"terminology_id"`),
  `DV_TEXT` (`"formatting"`, `"language"`, `"encoding"`), `DV_ORDINAL` (`"ordinal"`, `"symbol"`) and
  the encapsulated types (`"formalism"`, `"media_type"`, `"size"`, `"charset"`, `"uri"`).
  Conditions already written in the flat pipe syntax keep working.
- toFHIR: a mapping whose FHIR path walks *through* a single-valued element that an earlier walk already
  built (a sibling mapping, or an earlier occurrence of the same one) now continues into that element
  instead of replacing it, so what was there is kept. A repeating openEHR element mapped to
  `$resource.code.coding` yields one `code` with all its codings rather than only the last, and a `manual`
  on `$resource.identifier.system` no longer discards the `identifier` a sibling mapping filled — a
  `type: NONE` parent is no longer needed to merge them (it remains the order-independent way to do so).
  Lists are unaffected: a re-walked list element still appends. References are unaffected: walking through
  one (a `$reference` mapping, or a path continuing with `resolve()`) still replaces it, so an
  identifier-only Reference is still superseded by the resolved one.
  Existing mappings to check: a writer that was redundant with what an earlier mapping already produced
  was masked by the replacement and now adds a second entry — e.g. a `manual` adding the `KVZ10` type
  coding to an identifier whose `DV_IDENTIFIER` already carries that type. Guard such fallbacks with an
  `openehrCondition` (`targetAttribute: "type"`, `operator: "empty"`), as the KDS Person mapping now does.

## [3.0.1] - 2026-09-09
### Added
- `$toopenehr` now reports a `multiple-matches` OperationOutcome warning when a Bundle's entries
  reference more than one subject (or carry more than one Patient entry), naming the conflicting
  subjects; the mapping still completes — one Bundle maps to one Composition, so partitioning per
  subject remains the caller's responsibility

### Fixed
- FHIR `instant` targets now preserve the source date/time's offset and lexical form instead of
  re-rendering it in the server's zone, matching the 3.0.0 `dateTime` fix
- fractional seconds on zoneless date-times are no longer truncated in the FHIR → openEHR direction;
  sub-second precision now survives byte-identically in both directions (pinned by contract tests)
- conditions from mappings persisted before the plural field migration (singular `targetAttribute` /
  `criteria` keys) are normalized again: the persistence round trips (Gson, Spring Data) bypass the
  Jackson-level normalization and dropped the values, which silently disabled the condition in
  evaluation and threw an NPE during helper creation when such a model was loaded from the database

## [3.0.0] - 2026-09-04
### Security
- dependency bumps resolving all 12 HIGH CVEs from the Trivy scan (issue #182), but taken to the newest
  currently available versions:
  - Spring Boot 3.3.2 → 3.5.16 (pulls Tomcat 10.1.55 — CVE-2025-48988/-48989/-55752; Spring Framework
    6.2.19 — CVE-2025-22235/-41249, CVE-2024-38816/-38819; json-smart 2.5.2 — CVE-2024-57699)
  - HAPI FHIR 7.2.1 → 8.12.0 (pulls org.hl7.fhir.core 6.9.12 — CVE-2024-45294/-51132/-52007)
  - ucum 1.0.9 → 1.0.10 (CVE-2024-55887 was already fixed at 1.0.9; taken to latest)
  - archie 3.11.0 → 3.13.0 and springdoc 2.1.0 → 2.8.17, required for compatibility with the above
  - jackson-bom pinned to 2.19.4: jackson-databind 2.20+ removed the deprecated
    `PropertyNamingStrategy` constants Archie still uses (2.19.4 is the pairing the ehrbase SDK
    line itself ships with archie 3.13)
- HAPI 8 adaptations: `Narrative.div` instantiation resolves the field's own `XhtmlNode` type again
  (HAPI 8 annotates the child with the un-settable `XhtmlType` pseudo-type), and expected narrative
  fixtures updated for HAPI 8's XHTML composer serializing empty elements as `<td/>`/`<span/>`

### Added
- **FHIRconnect REST API operations** ([FHIRconnect-spec PR #93](https://github.com/SevKohler/FHIRconnect-spec/pull/93)):
  new FHIR Operations-framework endpoints mounted at the server root, alongside the unchanged direct
  `/openfhir/*` endpoints (see `docs/rest-api-operations.md`):
  - `POST /$tofhir` — input is a FHIR (R4) `Parameters` resource (`composition` valueString,
    `templateId`, nested `context` with `ehr_id`/`patient`/`who`/`onBehalfOf`); output is a Bundle that
    always includes an engine-generated `Provenance` entry (targets cover every mapped entry,
    `agent.who` from `context.who` or the configured engine device) and, when the mapping reported
    gaps, an `OperationOutcome` entry
  - `POST /$toopenehr` — input is the FHIR Bundle itself (no `Parameters` wrapper); `templateId` and
    `format=canonical|flat` as query parameters; output is `Parameters{composition, outcome?}`
  - query parameters can supply `templateId`, `format` and the short context fields, with the body
    taking precedence on conflict; a flat composition without a `templateId` is rejected with a 400
    `OperationOutcome` (`required`); all errors on the operations endpoints are `OperationOutcome`
    responses (`application/fhir+json`)
- subject population on `$tofhir`: empty (and only empty) top-level `subject`/`patient` Reference
  children of mapped resources are filled from `context.patient`, falling back to the new pluggable
  `PatientResolverInterface` (engine-side EHR-ID→patient resolution hook; NoOp by default)
- partial-failure reporting: a `MappingIssueCollector` is threaded through the mapping engines
  (additive, defaulting overloads) so skipped/unmappable elements are reported as `warning`/`incomplete`
  issues instead of being silently dropped — surfaced as an `OperationOutcome` Bundle entry (`$tofhir`)
  or the `outcome` parameter (`$toopenehr`)
- `openfhir.provenance.device-reference` / `openfhir.provenance.device-display` configuration for the
  default Provenance agent
- the legacy `/openfhir/toopenehr` endpoint now also accepts `format=flat|canonical` (taking precedence
  over the still-supported, deprecated `flat=` boolean), and the direct forms document the
  `application/openehr+json` / `application/fhir+json` media types — responses are byte-for-byte
  unchanged
- toFHIR: a `DV_DURATION` can now populate a FHIR `Duration`, converting the ISO 8601 string to a value
  plus a UCUM time code

### Fixed
- toFHIR: a `manual` block with multiple nested fhir paths sharing a prefix (e.g. `code.coding.code` +
  `code.coding.system` from `$fhirRoot`) no longer overwrites itself leaving only the last value
- toOpenEHR: a FHIR `Duration` no longer loses its unit on the way into a `DV_DURATION` or a `DV_TEXT`
- toOpenEHR: a `DV_IDENTIFIER`'s `|type` and `|assigner` no longer come back with a placeholder system
  prepended, so a `|type` of `Prescription number` no longer returns as
  `http://openehr.org/identifier/type::Prescription number`. `IdentifierParser` invents those
  placeholder systems on the way out for parts that carry no system of their own; the return leg
  re-emitted them as `system::value` instead of stripping them, as it already did for `|issuer`. A
  system that genuinely came from the source FHIR is unaffected.
- openehrCondition targetAttribute now correctly evaluates empty/not empty even when pin pointing a non-ending path
- when openehrCondition targetAttribute references recurring element, this is now correctly evaluated in condition
- toFHIR: FHIR Path casts to primitive types are now properly evaluated (as Integer -> IntegerType, etc.)
- a fhir path with no cast at all no longer throws a `NullPointerException` when its cast type is looked up.
- toOpenEHR: a `DV_PROPORTION`'s `|type` is no longer hardcoded to `2` (percent). FHIR has no field naming the
  kind of proportion, so it is derived from the denominator: 100 gives `2`, 1 gives `1`, an otherwise integral
  pair gives `4`, anything else `0`. A fraction (`3`) is never inferred, as a bare `Quantity` cannot distinguish
  it from an integer fraction. `|type` is now written only where a `|denominator` was, so a non-percent
  `Quantity` no longer claims to be a percent with no denominator at all — an invalid `DV_PROPORTION` a strict
  server may reject. A percent is recognised from either the UCUM code or the unit, so a device sending a bare
  `97 %` maps correctly with nothing else to go on.
- toFHIR: a `DV_PROPORTION` that is not a percent no longer loses its denominator. Only a percent has a faithful
  FHIR representation (UCUM `%`); every other kind was reduced to its numerator, so a 3/4 ratio arrived as a bare
  `3`. The denominator is now carried on a `proportion-denominator` extension and the openEHR `|type` on a
  `proportion-kind` extension, which is what lets kinds the denominator alone cannot re-derive survive a round
  trip. The return leg prefers a carried `|type` over deriving one.

### Changed
- **fhirConditions are no longer compiled into the FHIRPath string** (`Observation.component.where(...)`-style
  splicing). Plain mapping paths are evaluated as-is and conditions are applied programmatically
- `Condition` is now plural-only: the deprecated singular `targetAttribute`/`criteria` fields were removed from
  the model. YAML/JSON mappings using the singular keys keep working — they are normalized into
  `targetAttributes`/`criterias` at deserialization time.
- all `targetAttributes` of a fhirCondition are now evaluated with the OR-implied semantics the schema documents
  (previously only the first attribute was baked into the where clause), and a `type` condition compares against
  all `criterias` (previously only the first)
- a fhirCondition without `targetAttributes` (e.g. a bare `type` condition carrying only targetRoot and
  criteria) is never treated as path-filtering — it only feeds the type gate
- **date/time values now keep their source's timezone offset in both directions, and no longer gain
  one that was not there.** Offsets are preserved exactly as written: `Z` stays `Z`, `+00:00` stays
  `+00:00`, `+01:00` keeps its wall-clock reading.
- `BootstrapService` extension points widened so a distribution can add file types of its own to the bootstrap
  scan instead of running a parallel one: `classify`, `apply`, `resolveExisting`, `saveLedgerEntry` and
  `relativePath` are now `protected`, and `FileType` is public. A subclass can override `classify` to recognise a
  new suffix and `apply` to route that one type elsewhere, delegating every other type to `super` and inheriting
  the directory walk, hash comparison, ledger and summary unchanged. No behaviour change here — no bodies moved,
  and with no subclass on the classpath nothing dispatches differently.
- `FileType` gained a `CONCEPTMAP` constant, so the ledger's `entityType` and the `BootstrapSummary` breakdown
  share one vocabulary across distributions. It is inert in this project: `classify` never returns it, and the
  `upsert` arm it forces is unreachable.


## [2.2.5] - 2026-08-17
### Added
- KDS v1.0 mappings in unit tests
- support for PARTY_PROXY (from Reference and Idenifier)
- `unidirectional` can now also be declared in the header (`spec`) of a mapping file, in which case
  the whole file is treated as unidirectional and is skipped when mapping in the opposite direction.
  A `unidirectional` on an individual mapping still takes precedence, so the header acts as the
  default for mappings that don't declare one. (#98)
- `POST /$bootstrap` — re-runs the bootstrap directory scan without a restart, returning a JSON summary
  (`created`, `updated`, `unchanged`, `failed` and a per-file breakdown). Returns `409` if a run is already in
  progress.
- `GET /bootstrap` — lists the bootstrap ledger of the logged-in user: which files have been bootstrapped, from
  which path, and which entity each one created.
- bootstrapped files are now re-applied when their content changes. Each bootstrap ledger entry records a SHA-256
  hash of the file content and the id of the entity it created, so a re-run (on startup or via `POST /$bootstrap`)
  creates new files, updates changed ones **in place under the same entity id**, and skips unchanged ones. Files
  that were bootstrapped before but are no longer on disk are reported with a warning; their entities are left
  untouched. Ledger rows written by earlier versions have no hash and are treated as changed, which re-applies
  them once and backfills the new fields without creating duplicate entities.
### Changed
- bootstrap ledger entries are now keyed by the file's path relative to the bootstrap dir instead of its bare
  filename, so identically named files in different sub-folders no longer collide, and they are written with the
  tenant they were created under.
- `BootstrapEntity` gained four fields: `path`, `contentHash`, `entityId` and `entityType`, and now extends
  `UserBasedEntity` like the other entities

### Fixed
- a sub-directory whose name ended in `.yaml`/`.yml`/`.opt` was processed as if it were a mapping file after being
  recursed into
- toFHIR: `dosage.doseAndRate` Range values are no longer dropped, so both a dose Range
  (`DV_INTERVAL<DV_QUANTITY>` in `Dosis`) and a rate Range now survive the roundtrip instead of
  producing a dosage with only `route`. Three gaps contributed: a `Range` had no branch in the FHIR
  instance populator and so was silently discarded; programmed mappings never set the detected RM
  type, so a `type` openEHR condition could not tell an interval-valued element from a
  quantity-valued one; and the dosage custom mappings were handed the unresolved template path
  (with `[n]` placeholders) instead of the composition's concrete flat keys, so they found no
  values to read. (#94)
- toFHIR: values no longer leak between FHIR list entries when the same slot archetype is instantiated
  more than once. The openEHR occurrence index of a data point (the `0` in `prefix:0`) addresses a
  position inside the source cluster, not a position in the FHIR list it is being written to, and was
  being used as the latter. With two instances of the same slot feeding one list — e.g. a Patient's
  `name` receiving both an official name and a maiden name from two `CLUSTER.structured_name.v1`
  clusters — the second mapping's index restarted at 0 and overwrote the first entry, so the official
  name got `use: maiden` and the maiden name lost its `use` entirely. Each entry now binds to the
  element its own mapping is building. (#90)
- toOpenEHR: a minute-denominated infusion `rateRatio` (e.g. 1500 mg / 30 min) is now stored as a
  `PT30M` administration duration instead of `PT30H`. A DV_DURATION can only be written to the flat
  format through its `|day`/`|hour`/`|minute`/`|second` components, and the ehrbase SDK (2.19.0)
  unmarshaller builds the value as `ofHours(hour) + ofHours(minute) + ofHours(second)`, inflating
  every sub-hour component to hours. The decoded duration is now corrected against the components
  that were actually written. Hour- and day-denominated rates were never affected. (#92)
- Non-daily dosage schedules are now reconstructed as `timing.repeat` when mapping to FHIR. Previously the period stored in the openEHR `timing_nondaily.v1` cluster was dropped, leaving the schedule only as prose in `dosage.text` (#95)
- KDS mappings (test suite) for #93
- toFHIR: an openEHR `null_flavour` on an ELEMENT is now reconstructed as a FHIR
  `data-absent-reason` extension on the FHIR primitive it maps to, so it is serialized as the
  primitive's sibling element (`_city`, `_line`, …) instead of being dropped. openEHR null flavours
  are translated to their FHIR equivalents (`masked`/272 → `masked`, `unknown`/253 and
  `no information`/271 → `unknown`, `not applicable`/273 → `not-applicable`). This is generic
  plumbing and requires no per-field mapping expression. Complex datatypes are left untouched,
  since elements such as `Observation.value[x]` carry a dedicated sibling `dataAbsentReason`
  element instead. (#91)
- any condition not amended against a web template threw an NPE, now fixed

## [2.2.4] - 2026-06-16

### Fixed
- AQL generation proper paths for CodedText, CodePhrase
### Added
- ability to specify hardcoded AQLs for specific contexts via `_query` in context mapping files. `_query` is a list of
  entries, each with an `aql` string and a `rules` list. When a toAQL request matches any rule in an entry, the
  hardcoded `aql` is returned directly instead of generating AQL dynamically. Rules are matched against the incoming
  FHIR request as follows:
  - **Operation** (e.g. `$summary`) — matches if the parsed URL contains that operation (e.g. `Patient/123/$summary`)
  - **Resource with query params** (e.g. `Observation?category=height`) — matches if the resource type equals the rule
    resource and all key-value pairs in the rule are present in the incoming query params (in any order; the request
    may have additional params beyond what the rule specifies)
  - **Resource only** (e.g. `Condition`) — matches any request for that resource type regardless of params

  Example:
  ```yaml
  _query:
    - aql: "SELECT c FROM EHR e[ehr_id/value='{{ehrid}}'] CONTAINS COMPOSITION c WHERE c/archetype_details/template_id/value='something'"
      rules:
        - "$summary"
    - aql: "SELECT c FROM EHR e[ehr_id/value='{{ehrid}}'] CONTAINS COMPOSITION c WHERE c/archetype_details/template_id/value='something-else'"
      rules:
        - "Observation?category=height"
  ```
  - ordinal mappings
### Changed
- certain deprecated fields in model mappings are now left out from serialization (fhirCondition, criteria, ..)

## [2.2.3] - 2026-05-23

### Fixed

- `DateType` mapping now added (when FHIR field type is https://hl7.org/fhir/R4/datatypes.html#date)
- context mapper is now properly found also by incoming Bundle.meta.profile, if incoming Resource if of type Bundle (previously one of Bundle.entries had to have a matching profile)
- STU3 ofType regression, because this function doesn't exist so certain STU3 fhirConditions weren't evaluated
- mapping case when you would map only an extension to a 'code' primitive where that 'code' was a recurring element (i.e. AllergyIntolerance.category)

### Added

- `other_participations` mapping (`perfomer` from/to Reference, `function` from/to DV_TEXT)
- New `feederAudit` custom mapping code: when referenced in a model mapping, automatically serializes data point
  referenced by `with.fhir` and places it in `feeder_audit`. Formalism is set to `application/fhir+json`.
  OriginatingSystemAudit.systemId can be passed in as first argument of the mappingCode (i.e.
  `feederAudit(system-of-mine)`). This is an optional parameter, however if it's not passed in, a value of `openFHIR`
  will be hardcoded, as it's a required field in openEHR RM.
  See [blood-pressure.model.yml](core/src/test/resources/blood_pressure/blood-pressure.model.yml)
  and [blood-pressure-parent.model.yml](core/src/test/resources/blood_pressure/blood-pressure-parent.model.yml) for
  examples.
- added `_bundleMetadata` in context mappings. By default, openFHIR always produces a Bundle of type `collection`
  without any
  additional metadata information on the Bundle (unless specified with model mappings when hierarchy allows that). With
  `_bundleMetadata`, you can now override this behavior by specifying `type`, `profile`, `identifier_system` and
  `identifier_value` (if identifier_value is not defined, but identifier_system is, value of the identifier will be
  autogenerated UUID). `_bundleMetadata.profile` is not to be mistaken with `context.profile.url`, which is needed to
  evaluated for which incoming FHIR Resources this specific context is applicable
- tests for certain EPS sections (mappings from [freshEHR](https://github.com/freshehrteam/EHDS/tree/main/Mappings))
- ability to hardcode leaf types (i.e. |function)

### Changed

## [2.2.2] - 2026-05-19

### Fixed

- ad-hoc Composition generation when a section was given a name and ended up with AQL path name/value=''
- fhirCondition 'one of' and 'not of' now properly evaluated even if subpath matches
- `spec.fhirConfig.structureDefinition` in model mappings now implicitly asserts that incoming IBase is of same type (
  going FHIR->openEHR) and skips a mapping if it's not
- `coded_text_value` leaf type now added when multiple options are possible on a field
- if a mapping only has manualMappings as children, possible-rm-types should be propagated to the children mappings

### Added

- tests for IPS Medical Devices section (unverified mappings)
- added a docker hub build action that builds arm64 compliant docker image
- IPS post-processing logic, which makes sure Bundle produced is of type `document` and also adds Bundle profile and
  required Bundle identifier
- support for `DV_PARSABLE` (at the moment, it always assumes |formalism of text/html)
- narrative generation templates for medical devices and procedures

### Changed

- engine now by default moves contained Resources to separate Bundle entries (can be changed by setting
  `openfhir.contained-to-separate-entities` to `false`)
- fhirCondition operator 'type' can now be used also as filtering rather than just conditioning the whole mapping (
  unless a mapping has no children, then it's only excluding)
- when adding coded text manual mappings and a field type is `TEXT`, it will be populated properly as coded text

## [2.2.1] - 2026-05-04

### Changed

### Added

- `generateNarrative` programmed mapping now accepts an optional second argument specifying a profile URL, e.g.
  `generateNarrative(entry, http://hl7.org/fhir/StructureDefinition/Condition)`

### Fixed

- templates for narrative generation are now properly overridable by providing own template
- condition and allergy narrative templates now correctly filter bundle entries by resource type
- narrative generation no longer fails with `NoSuchMethodException` when iterating bundle entries

## [2.2.0] - 2026-05-02

### Changed

- All openfhir-specific configuration properties now use the `openfhir.` prefix for consistency:
    - `bootstrap.dir` → `openfhir.bootstrap.dir`
    - `bootstrap.recursively-open-directories` → `openfhir.bootstrap.recursively-open-directories`
    - `db.type` → `openfhir.db.type`
    - behavior when a mappins is only a manual mapping, in which case a NONE is now
      implied [#54](https://github.com/openFHIR/openfhir/issues/54)

### Added

- Added mongo indexes to optimize performance
- memory optimizations
- `DELETE /opt/{id}` — delete an Operational Template by ID
- `DELETE /fc/model/{id}` — delete a FHIR Connect model mapper by ID
- `DELETE /fc/context/{id}` — delete a FHIR Connect context mapper by ID
- Creating a new release now triggers a workflow publishing Maven packages to GitHub Packages
- `link` is now a supported keyword in model mapping (although not yet implemented, but mapping creation won't fail if
  it contains this option)
- KDS mappings and tests amended to support FhirConnect release1 of the library
- Additional openEHR Data Types for AQL mappings
- Support for different FHIR versions: STU3, R4 (was supported before), R4B, R5
- mapping of `|other`
- New `generateNarrative` custom mapping code: when referenced in a model mapping, automatically generates a FHIR
  narrative (`text`) on the resource being built during openEHR→FHIR mapping using HAPI's built-in Thymeleaf narrative
  generator

### Fixed

- `GET /opt/{id}`, `GET /fc/model/{id}`, `GET /fc/context/{id}` now return 404 instead of 200 with empty body when the
  resource is not found
- search of opt by templateId now filters properly (before it returned all)
- `IParser` is now created per-call instead of shared as a singleton, fixing a potential thread-safety issue under
  concurrent requests
- when a `manual` mapping has a `fhirCondition`with `$fhirRoot`, this is now correctly evaluated
- fhircondition `type` is now properly evaluated even when fhirPath has a resolve()
- fhircondition `type` is now properly evaluated even when Resources are nested in a Bundle
- when followed-by mapping is referencing a `$resource`, it is now correctly evaluated

## [2.1.0] - 2026-04-07

### Added

- MappingHelper to the `PrePostFhirInstancePopulator` method signature
- Added ability to collect metrics for mapping executions (see `MappingMetricsLogger`)
- `*Manager` as a proxy class inbetween consumers and transactional `*Services`

### Fixed

- criterias are properly evaluated when multiple (previously only 0th criteria was evaluated)
- preprocessor fhircondition no longer results in a mapping going openehr->
  fhir [#35](https://github.com/openFHIR/openfhir/issues/35)

### Changed

- `bootstrap.recursively-open-directories` now defaults to true, meaning openfhir engine will go through all directories
  and subdirectories of the bootstrap location to find mappings and contexts

## [2.0.5] - 2026-03-23

### Added

- DV_TEXT can implicitly be mapped to/from DV_CODED_TEXT

## [2.0.4] - 2026-03-23

### Fixed

- when mapping to FHIR Enumeration that's a List (like AllergyIntolerance.category), this is now properly mapped and
  serialized (previously HAPI serialization was throwing errors)
- criterias are properly evaluated when multiple (previously only 0th criteria was evaluated)

### Added

- IPS tests
- CodedText <> Enumeration mapping
- Additional sections to IPS mappings and tests on the codebase

### Changed

- interface on `ToFhirPrePostProcessorInterface.postProcess` now includes also the context, opt and compositions

## [2.0.3] - 2026-03-20

### Fixed

- manual mappings may produce duplicate results due to incorrect manual mapping construction
- fhirpath with fhirconditions was in some cases wrongly constructed, resulting in missin mappings
- $reference can be suffix with further AQL path when necessary
- AQL generation now fallbacks to archetype-only AQL when no param matches
- logging when something goes wrong in toAql now works (previously stacktrace was not logged)

### Added

- DV_TEXT maps to CodeableConcept.text
- ability to transform discrete ContentItems on the fly
- ehrid is now replaced with the ehrid coming in the request in toAql translation

## [2.0.2] - 2026-03-15

### Added

- tests for toAql translation
- abbility to translate separate ContentItems not necessarily the whole Composition

### Fixed

- toAql now properly exposed via RESTful API (/openfhir/toaql), but still a BETA feature

## [2.0.1] - 2026-03-14

### Added

- BETA feature of translation of FHIR Search to AQL ([fhir-search-to-aql.md](docs/fhir-search-to-aql.md))

### Changed

- removed PreAuthorize from openfhir controller (although it didn't have any functionality before either)

### Fixed

- when a duplicate OPT is trying to be created, server now responds with 400 not 500
- fixed DV_TEXT (String) to CodeableConcept mapping (now maps to CodeableConcept.text, before it didn't map at
  all) [issue#13](https://github.com/openFHIR/openfhir/issues/13)
- when there is more than 1 possible rmType, engine now correctly finds the right one (when openEHR -> FHIR, this is
  done by deducing rmType based on the data; when going FHIR->openEHR it is based on FHIR
  type) [issue#14](https://github.com/openFHIR/openfhir/issues/14)

## [2.0.0] - 2026-03-01

Major rewrite of openFHIR, incorporating features from the former commercial version and the open-sourced
medblocks/openfhir project, which has now been deprecated in favor of this repository.
