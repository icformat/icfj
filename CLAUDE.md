# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repo is

A Java 11 library that parses, validates, builds in-memory, and writes **Indent Comma Format (ICF)** files. The format spec lives at `icf_format_specification_v_1.md` and the public API is documented in `DOCUMENTATION.md` — read those before changing parser/writer behavior.

A companion format spec for index files (`icx_index_specification_v_1`) also lives in the repo. The library generates ICX **as another `IcfDocument`** via `IcxGenerator` / `Icf.generateIcx(...)` — that document is then serialized with the standard `IcfWriter`. Output uses standard ICF row syntax (`= a, b, c`) rather than the spec's bare-row form, so it round-trips through this library's parser. A dedicated ICX parser is not implemented; ICX text is read back via the regular `Icf.parse(...)`.

## Build & test

Maven 3.9+ with a JDK ≥ 11 on `PATH` (the dev environment uses Temurin 21; the build uses `<release>11</release>` so consumers see Java 11 bytecode).

```powershell
mvn test                                       # compile + run all tests
mvn clean test                                 # wipe target/ first (do this if you removed files)
mvn -Dtest=IcfWriterTest test                  # single test class
mvn -Dtest=IcfParserTest#parsesSpecExampleIntoExpectedNode test   # single method
mvn package                                    # build the jar
```

There is no separate lint step — the compiler is the only static check.

## Architecture: the big picture

ICF is **schema-driven**. A document declares a hierarchy of named nodes once (one or more `@schema` blocks, each optionally `@schema id=...`), optionally carries user metadata (`@metadata`) and shared reference data (`@masters`), then stores records positionally (`@data` + `@record`) using rows of comma-separated values matched to the schema's field order. Section order is `header directives → @metadata → @schema(s) → @masters → @data`. Records may select among multiple schemas via the `schema=` record attribute. The library mirrors this in three layers that must stay aligned:

1. **`org.icformat.icfj.model`** — the in-memory model, pure Core Java, **no external dependencies**:
   - `IcfNode` (abstract) → `IcfObject` / `IcfArray` / `IcfString` / `IcfNull` / `IcfMissing` — the data DOM (JSON-tree-style, with `path()` returning `IcfMissing` for safe chaining).
   - `SchemaNode` + `IcfSchema` — the schema DOM. `IcfSchemas` is a keyed collection of these (one per `@schema id=...`); the document holds an `IcfSchemas`, with `getSchema()` returning the default for backward compatibility.
   - `IcfMasters` — typed map of `Type → IcfArray<IcfObject>` for the `@masters` section. The first field of each row is the primary key (per spec); `find(...)` and `resolveReference("Type:Id")` use it.
   - `IcfMetadata` — `@`-directives (resolves `@delimiter`/`@escape` to actual chars). Also stores the `@metadata` user-defined section (spec §5) in a separate map accessed via `putUserMetadata`/`userMetadataAsMap`.

2. **`org.icformat.icfj.parser.IcfParser`** — single-pass, **resilient**: it never throws on content errors; it collects `ValidationMessage`s and returns a best-effort `IcfDocument` inside a `ParseResult`. The `Icf` facade decides whether to surface errors as `IcfParseException`. The state machine has five sections (`HEADER → METADATA → SCHEMA → MASTERS → DATA`); the masters reader uses a simple "current type" pointer instead of an indentation stack, because masters are flat (one `Type:` then rows, no nesting). Schema and data each use their own indentation stack that pops frames whose `indent >= current` before reading the parent. Multiple `@schema id=X` directives each restart the schema stack against a new `IcfSchema` keyed by `X`; records pick the right schema for data parsing via the `schema=` attribute, falling back to `IcfSchemas.getDefault()`.

3. **`org.icformat.icfj.writer.IcfWriter`** — schema-driven serializer. Two entry points:
   - `write(IcfDocument)` — uses the document's own `IcfSchema`; this is the round-trip-faithful path.
   - `write(IcfNode)` — calls `SchemaInference.infer(...)` to derive a schema from a programmatically built node, then writes via the same routine.

The `Icf` class in the root package is the **only** intended entry point for casual users.

## The "leaf XOR container" invariant

ICF cannot represent a node that mixes scalar fields and child objects at the same level. A schema/data node is either:
- a **container** — has children, mapped to a nested object, never gets a `= row`; or
- a **leaf** — has only scalar `fields`, gets one `= row` (object) or many (collection, `Name[]:`).

The same `[a, b, c]` syntax means "child names" in containers and "scalar field names" in leaves — disambiguated by whether children are declared.

Both halves enforce this:
- Parser raises `ROW_ON_CONTAINER` if a row appears under a node with children.
- `SchemaInference` throws `IcfWriteException` on mixed objects, with a message naming the offending node.
- `IcfWriter.writeDataNode` throws `IcfWriteException` (since 1.0.1) when a record's shape doesn't match the schema's declared kind — a collection node receiving non-array data, or a container node receiving non-object data. Pre-1.0.1 these mismatches silently emitted a bare `Name:\n` header with no rows; the new throw surfaces stale schema/record drift instead of producing an empty section that looks like a bug.

When changing parser or writer behavior, preserve this invariant or you'll break round-trips.

## Spec gotchas that shape the code

- **`null` ≠ empty string.** A bare `null` literal becomes `IcfNull`; a `,,` cell becomes `IcfString("")`. They must remain distinct end-to-end.
- **Escaping is context-sensitive.** `IcfEscaper` exposes three escape functions; pick the right one or the writer over-escapes:
  - `escape(...)` — conservative, for declaration names and field-list entries (covers `[ ] : = @ #` plus delimiter, escape, control).
  - `escapeValue(...)` — minimal, for row values (only delimiter, escape, and `\n \t \r`). Keeps master references like `Vendor:VEN001` and emails like `vendor@example.com` legible, matching the spec examples.
  - `escapeAttribute(...)` — for `@record` attribute values; escapes whitespace (spaces separate attributes) and the escape char. `=` is *not* escaped because the parser splits on the first `=`.
  Unescape is unified — `unescape(...)` handles all three on read.
- **Record attributes.** Tokenized with escape awareness, so `note=South\ Zone` survives. Keys and values are unescaped and trimmed. Reserved names with shorthand getters on `IcfRecord`: `id`, `uuid`, `created`, `modified`, `revision`, `schema`. The `schema=` attribute drives multi-schema record interpretation.
- **Row markers** (spec §9). `=` is the **single-row-object** marker; `-` is the **collection-row** marker. The parser accepts either in every context (data records, masters, ICX). The writer chooses one based on the schema node's `isCollection()` flag — collection nodes get `-`, leaf objects get `=`. For masters, the type's schema declaration (`Vendor[]:` vs `Vendor:`) drives the same choice.
- **Compact Object Syntax** (spec §12). `Vendor:VEN001, ABC, Coimbatore` on a single data line is equivalent to `Vendor:` + `= VEN001, ABC, Coimbatore`. Detection: line doesn't start with a structural char (`=`, `-`, `<<`, `[`, `@`), the *first* unescaped colon has no whitespace before it, and at least one character follows the colon. Anything to the right of that colon is parsed exactly like a `=` row's value list. Master references in row values like `Vendor:VEN001` are *not* compact syntax because they appear inside `= ...` rows, not as standalone lines.
- **UTF-8 BOM** (spec §24). A single leading `﻿` is stripped in the `Job` constructor — keep the strip at the very top of any new parser entry point.
- **Version compatibility** (spec §23). The parser implements ICF 1.0 (`IcfParser.SUPPORTED_MAJOR_VERSION`/`SUPPORTED_MINOR_VERSION`). Higher major → error and continue best-effort; higher minor → warning and continue.
- **ICX shared `index[]:` fallback** (ICX spec §5). When a `@masters` or `@data` type isn't declared anywhere, the parser synthesizes a `SchemaNode` using the fields of the document's `index` / `index[]` top-level node. This is what makes externally-produced ICX with the preferred shared-schema style parse cleanly. The `findSharedIndexSchema` helper is the single source of truth; both the master lookup and the record-data lookup use it.
- **`@kind` and `@records` headers** (latest spec additions). The writer special-cases both directives so that:
  - `@kind` is always emitted **first**, defaulting to `"icf"` if the document carries no kind. `IcxGenerator` seeds metadata with `@kind icx`. Both producers and consumers see the format declared on the first directive line.
  - `@records` is auto-computed from `document.getRecords().size()` unless the metadata carries an explicit value &mdash; the latter is how `IcxGenerator` declares total index entries (master rows + source records), since the ICX document holds them all in a single synthetic ICF record. When extending these rules, keep the special-case in `writeDocument` (it skips `kind`/`records` keys in the generic directive loop to avoid duplicate emission).
- **`@hashmethod` and the checksum directives** (latest spec additions). `@hashmethod` selects the checksum algorithm for both ICF and ICX: default `sha256` (`IcfMetadata.DEFAULT_HASH_METHOD`), built-ins `md5`/`crc32`, with `crc32c`/`xxh3` *reserved names* for a future pluggable hash-method registry. Checksum values are self-describing (`sha256:...` prefix). The checksum engine is `org.icformat.icfj.checksum.Checksums`, a thread-safe **registry** of `HashFunction`s (`byte[] digest(...)` → hex-encoded + `method:` prefix). `sha256`/`md5`/`crc32` are registered out of the box (stdlib: `MessageDigest`, `java.util.zip.CRC32`); apps add more via `Checksums.register(name, fn)` — including the reserved `crc32c`/`xxh3` names. `isSupported(method)` (registry lookup) gates whether a value can be computed; reserved-but-unregistered names return false, so callers degrade gracefully. ICX adds three file-level checksum directives (ICX spec §4): `@checksum` (the ICX file itself), `@sourcechecksum` (ICF content, mirrors the ICF's own `@checksum`), and `@sourcefilechecksum` (full ICF file incl. metadata). All four are plain pass-through directives — they flow through the writer's generic directive loop, no special-casing. `IcxGenerator` now: emits `@hashmethod` (inheriting the source ICF's when present, else `sha256`); sets `@sourcechecksum` by copying the ICF's `@checksum` if present, else computing it over the source's *canonical content* (`canonicalContentBytes` re-serializes the source via `IcfWriter` and slices from the `@schema` directive onward — default 2-space/LF form, excluding metadata, per §19); computes `@sourcefilechecksum` over the literal `sourceText` when supplied; and computes each per-record `Checksum` in `SourceScan` with the chosen method. Unsupported (unregistered) methods leave the computed fields empty (generation never throws); registering a provider for `crc32c`/`xxh3`/etc. makes `IcxGenerator` compute them automatically (it only consults `Checksums.isSupported`). The §19 content bytes come from `IcfWriter.canonicalContentBytes` (package-private static): it re-serializes via a default-options `IcfWriter` and slices from the `@schema` line (skipping `@schema-url`), so the value is canonical regardless of the caller's `WriterOptions`. `IcxGenerator` and the writer's `@checksum` injection share this one helper, which is why an ICF's `@checksum` equals the ICX's `@sourcechecksum` for the same document. **Write-time `@checksum`** (ICF spec §19, and the ICX's own file-integrity `@checksum`) is opt-in via `WriterOptions.computeChecksum(true)` (default off, so round-trips are unaffected): `IcfWriter.writeDocument` then drops any stored `@checksum` from the generic directive loop and emits a freshly computed one after `@records`. No chicken-and-egg, because the hash covers only content sections, never the metadata where `@checksum` lives. The facade exposes this as `Icf.writeWithChecksum(...)` (four overloads mirroring `Icf.write(...)`), backed by a shared checksum-enabled writer; plain `Icf.write(...)` stays checksum-free.
- **Two master-schema styles.** Both work and round-trip: (a) legacy `masters:` container with type children inside any schema; (b) new style where master types are top-level collections inside a dedicated `@schema id=Masters` block. `IcfParser.findMasterTypeSchema` searches across all schemas in priority order (legacy container first, then top-level), and the writer mirrors that logic.
- **Preformatted text blocks** (spec §18). `<<TAG ... TAG>>` opens a verbatim region under a leaf node — reserved characters carry no meaning inside, and the contents become a single value (filling the leaf's only field). Two design points worth knowing when touching this code:
  1. The parser holds a small piece of mode state (`inTextBlock`, `textBlockTag`, `textBlockIndent`, `textBlockBuffer`, `textBlockOwner`) checked at the top of `run()` before anything else — so `@`-directives, `#`, and structural characters are deliberately *not* interpreted while a block is open.
  2. The parser strips the opening tag's indentation prefix from each content line (YAML literal-block style). The writer re-applies that prefix when emitting a block. The two together make multiline values stable across parse → write → parse without indentation bloat. The spec's "preserve exactly" language is honored *relative to* the opening tag's column.
- **Scalar arrays are not native to ICF.** The writer materializes them as a collection of single-field rows using `WriterOptions.scalarArrayField` (default `"value"`). Round-trip of `["a","b"]` becomes `[{value:"a"},{value:"b"}]` — this is by design.
- **Field-list-on-container is informational.** For container nodes, the `[Project, Vendor]`-style list lists child names; the parser ignores it for data shape (it's reproduced on write for fidelity).
- **Indentation.** 2-space recommended, tab triggers a `TAB_INDENT` warning but doesn't break parsing (tab counts as 1).

## Dependency policy

The main library has **zero runtime dependencies** (only JUnit at test scope). Jackson was previously a bridge but was removed; do not reintroduce it or any JSON/XML/CSV library to the core. JSON output is handled by `IcfNode.toJsonString()` / `toPrettyString()` in pure Core Java.

## Keep DOCUMENTATION.md in sync

`DOCUMENTATION.md` is the canonical reference for the public API. **Whenever a change adds, renames, removes, or meaningfully changes the signature of any `public` member (method, constructor, constant, or class)**, update `DOCUMENTATION.md` in the same change. This is not optional — out-of-date docs are worse than no docs.

Practical checklist when touching a `public` API:
1. Open `DOCUMENTATION.md` and find the table for the owning class. If the class is new, add a new numbered section in the right neighborhood (facade → model → document/record → schema/metadata → validation → writer → parser → exceptions).
2. Add / edit / remove the row to match the new signature. Keep descriptions one line; preserve the existing table style and section numbering.
3. If the change also affects observable behavior worth flagging (a new diagnostic code, a spec gotcha, a new escape context), update the relevant prose section ("Common diagnostic codes", "ICF semantics worth knowing").
4. If the public surface change implies a new architectural concept, update this `CLAUDE.md` too.
5. Run `mvn test` — green tests + updated docs is the bar for "done".

Internal/private/package-private members do not belong in `DOCUMENTATION.md`. If you are unsure whether something is part of the public API, check whether it appears in a `public` class with a `public` (or `protected`) modifier and is not in an internal-named package; if yes, it is public.

## Test layout

JUnit 5 (`org.junit.jupiter`). Four canonical fixtures:
- `src/test/resources/invoice.icf` — original spec example, single anonymous schema, no masters/attributes.
- `src/test/resources/invoice_with_masters.icf` — exercises the legacy `masters:` container, master references, and escaped-whitespace attributes (`note=South\ Zone`).
- `src/test/resources/multi_schema.icf` — `@metadata`, multiple `@schema id=...` blocks, top-level master collections, `-` master rows, and `@record schema=...`.
- `src/test/resources/textblock.icf` — three text blocks (OCR text with embedded `@record`/`#`/`:` characters, a JSON config block, an HTML body) under leaf nodes.

The strongest correctness checks are the four round-trip tests: `IcfWriterTest.roundTripsParsedDocumentSemantically`, `MastersAndAttributesTest.roundTripsMastersAndAttributesThroughTheWriter`, `MultiSchemaTest.roundTripsMultiSchemaDocument`, and `TextBlockTest.roundTripsFullTextBlockFixture`. Run these first whenever you change parser or writer output.
