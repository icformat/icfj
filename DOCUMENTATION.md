# icfj 1.2.0 — Public API

Java library to parse, validate, build, and write **Indent Comma Format (ICF)** files, implementing **ICF specification v1.1** (`icf_language_specification_v_1.1.md`) and **ICX specification v1.2** (`icx_index_specification_v_1.2.md`). Zero runtime dependencies; pure Core Java.

- **Group / Artifact:** `org.icformat:icfj`
- **Java:** 11+
- **Encoding:** all I/O uses UTF-8 (the ICF default)

> This file is the canonical reference for the public API. It is kept in sync with the source by hand &mdash; any change that adds, renames, or removes a public method (or a public constant / constructor) must be reflected here in the same change. See `CLAUDE.md` for the maintenance rule.

---

## What's new in 1.2

Library 1.2.0 implements the ICX v1.2 specification and the resolved-export facade. All additive.

- **ICX `Tags` / `Summary`** (ICX spec §6–§8) — `IcxGenerator` auto-harvests typed master references from every index row (master entries included — a master→master FK becomes a tag; de-duplicated, order preserving) and reads summaries from an app-supplied provider or the record's `summary=` attribute. Each optional column is appended to **every** index type's field list only when at least one row has content; other rows carry empty cells. Configure via the new `IcxOptions` (`harvestTags`, `tagProvider`, `summaryProvider`).
- **Tag join helpers** — `IcxGenerator.joinTags(...)` / `splitTags(...)`: tags join with `+`; a literal `+` or the escape char inside a tag is escaped (default `\`). Multi-tag cells are validated per joined tag by the parser's referential-integrity pass (ICX §7).
- **`@sourcebytes`** (ICX spec §5) — emitted by `generateIcx(..., sourceText)`: the UTF-8 byte length of the source text, a cheap staleness check. Typed getter `IcfMetadata.getSourceBytes()`.
- **ICX version-gate exemption** (ICX spec §14) — an ICX document's `@version` is the ICX spec version, so the ICF `@version` gate is skipped entirely for `@kind icx` documents (regardless of directive order). `@kind icf` behavior is unchanged.
- **Resolved export** — `Icf.writeResolved(document)` (+ `Path` overload) writes the document with Phase-5 resolution baked in: records (and master rows) replaced by resolved deep copies, schema field lists extended with the `!defaults` keys **and the observed override keys** not already declared (order: declared fields, then defaults-only keys, then override-only keys, collected from every record and master row bound to the node), and **all annotations dropped** from the output. The input document is never mutated. New `IcfObject.clearRowAnnotations()` supports this.
- `IcxGenerator.DEFAULT_ICX_VERSION` is now `"1.2"`.

## What's new in 1.1

icfj 1.1.0 implements the ICF v1.1 language specification. Every valid v1.0 document parses to the same data model as before (at most with new *warnings*).

- **Schema annotations** (spec §25–§32) — `!indexes`, `!defaults`, `!constraints`, `!expressions` inside `@schema`, attached to the enclosing object. Raw entries on `SchemaNode.getAnnotations()`; parsed views via `getIndexes()` / `getDefaults()` / `getConstraints()` / `getExpressions()`. Namespaced annotations (`!com.example.x`) are preserved; unknown non-namespaced names warn (`UNKNOWN_ANNOTATION`) but are stored.
- **Row annotations** (spec §46–§47) — `!overrides` (and namespaced names) after a `-`/`=` row in `@data`/`@masters`, bound to the immediately preceding row. Stored on the row's `IcfObject` (`getRowAnnotations()` / `getOverrides()`); rows without annotations pay no memory penalty.
- **Primary objects** (spec §39/§45) — the `primary=` record attribute (`IcfRecord.getPrimary()`) marks record-local master objects. `IcfDocument.resolveReference(record, "employee:2")` resolves primary-first, then falls back to global masters. New `checksum` record attribute shorthand (`IcfRecord.getChecksum()`).
- **Defaults + overrides resolution** (processing model Phase 5) — parsing stays raw; `IcfDocument.getResolvedRecordData(i)` / `resolveRecordData(record)` return a **deep copy** with `!defaults` filled into missing fields and `!overrides` applied per row. Empty strings and `null` literals are *present* and never defaulted. Expressions are preserved, never evaluated.
- **Multiline value rows** (spec §59–§60) — a row ending with a trailing unescaped delimiter continues on the following lines that are indented strictly deeper than the row-start line and are not structural; single-line and multiline forms are semantically identical. Works in `@data`, `@masters`, compact objects, and annotation entry rows.
- **Constraint validation** (spec §29/§65) — `required` and `unique` are validated over all rows bound to a schema node (masters + every record); violations are always warnings, never errors.
- **Row-marker discipline** (spec §41–§43, now normative) — `-` under a singleton or `=` under a collection warns `WRONG_ROW_MARKER`; compact syntax on a collection warns `COMPACT_COLLECTION_SYNTAX`. Parsing behavior is unchanged.
- **Reserved object names** (ICF spec §9, ICX spec §4) — schema nodes named after reserved directives (e.g. the legacy `masters:` container, or ICX 1.0's `index[]`) warn `RESERVED_OBJECT_NAME` in **every** document kind.
- **Version gate** — the parser now accepts `@version 1.1` silently; `1.2+` warns `HIGHER_MINOR_VERSION`; `2.0` errors. The writer's default header for programmatically built nodes emits `@version 1.1`.

- **ICX v1.1 alignment** (ICX spec `icx_index_specification_v_1.1.md`) — ICX now inherits ICF's language policies. The shared index structure is renamed `index[]` → `recordindex[]` (`index` is a reserved directive name): the shared-index fallback resolves `recordindex`/`recordindex[]` first and keeps `index`/`index[]` as an ICX 1.0 compatibility fallback (with the sanctioned `RESERVED_OBJECT_NAME` warning). `IcxGenerator` declares `@version 1.1` (`DEFAULT_ICX_VERSION`); generated ICX uses per-type collections and stays warning-free.

**Explicit non-goals in 1.1.0:** expression *evaluation* (spec-optional; `getExpressions()` only exposes the declared text) and a strict-validation mode.

---

## Quick start

```java
// 1. Read a file and navigate the data
IcfDocument doc  = Icf.parse(Paths.get("invoice.icf"));
IcfNode     data = doc.toIcfNode();
String city = data.path("indexdata").path("masterindex")
                  .path("Project").path("Location").asText();

// 2. Validate
ValidationResult result = Icf.validate(icfText);
if (!result.isValid()) result.getErrors().forEach(System.out::println);

// 3. Build a node from scratch and write it
IcfObject root = IcfNode.object();
root.putObject("vendor").put("id", "V001").put("email", "v@example.com");
root.putArray("items").addObject().put("sku", "A1").put("qty", 100);
String icf = Icf.write(root);
```

---

## 1. `org.icformat.icfj.Icf` — entry-point facade

Static methods that cover the whole lifecycle.

### Parse
| Method | Description |
|---|---|
| `IcfDocument parse(String text)` | Parses ICF text. Throws `IcfParseException` if it contains errors. |
| `IcfDocument parse(Reader reader)` | Reads UTF-8 from a `Reader`. |
| `IcfDocument parse(InputStream in)` | Reads UTF-8 from an `InputStream`. |
| `IcfDocument parse(Path path)` | Reads UTF-8 from a file. |
| `IcfDocument parseLenient(String text)` | Best-effort parse, never throws on content errors. Inspect issues via `validate(...)`. |

Comment lines (spec v1.1 §55) — lines whose first non-blank character is `#` (`IcfParser.COMMENT_CHAR`) — are ignored everywhere outside preformatted text blocks, exactly like blank lines. Comments are discarded on parse (the spec permits this), so the writer never re-emits them and they never affect checksums.


### Validate
| Method | Description |
|---|---|
| `ValidationResult validate(String text)` | Collects errors + warnings. Never throws on content problems. |
| `ValidationResult validate(Reader reader)` | |
| `ValidationResult validate(InputStream in)` | |
| `ValidationResult validate(Path path)` | |
| `boolean isValid(String text)` | True when `validate(...)` reports no errors. |

### Write
| Method | Description |
|---|---|
| `String write(IcfDocument document)` | Faithful — uses the document's own metadata and schema. `parse → write → parse` round-trips. Throws `IcfWriteException` when a record's shape doesn't match the schema's declared kind (collection node receives non-array data, container node receives non-object data, or a row value is non-scalar). |
| `String write(IcfNode data)` | Convenience — infers a schema from a built node. Object → one record; array → many. |
| `void write(IcfDocument document, Path path)` | Writes UTF-8 to a file. |
| `void write(IcfNode data, Path path)` | Writes UTF-8 to a file. |
| `String writeWithChecksum(IcfDocument document)` | Like `write`, but computes and emits a fresh `@checksum` over the canonical content (spec §19) using the document's `@hashmethod`, replacing any stored value. No checksum is emitted if the method is unregistered. |
| `String writeWithChecksum(IcfNode data)` | Like `write(IcfNode)`, but also emits a computed `@checksum`. |
| `void writeWithChecksum(IcfDocument document, Path path)` | Writes UTF-8 to a file, with a computed `@checksum`. |
| `void writeWithChecksum(IcfNode data, Path path)` | Writes UTF-8 to a file, with a computed `@checksum`. |
| `String writeResolved(IcfDocument document)` | Since 1.2.0. Writes with Phase-5 resolution **baked in**: records and master rows replaced by resolved deep copies (`!defaults` + `!overrides` applied), schema field lists extended with the `!defaults` keys and the **observed override keys** (declared fields, then defaults-only, then override-only), all annotations dropped from the output. Input never mutated. |
| `void writeResolved(IcfDocument document, Path path)` | Writes the resolved form as UTF-8 to a file. |

### Generate ICX (companion index)
| Method | Description |
|---|---|
| `IcfDocument generateIcx(IcfDocument source)` | Builds the ICX index as an `IcfDocument`. Serialize with `write(...)` to produce `.icx` text. Positional fields are empty. |
| `IcfDocument generateIcx(IcfDocument source, String sourceFileName)` | Also emits `@source <filename>`. |
| `IcfDocument generateIcx(IcfDocument source, String sourceFileName, String sourceText)` | Re-scans `sourceText` to populate `Line`, `Offset`, `Size`, and per-record `Checksum`; also emits `@sourcebytes` (ICX v1.2 §5). |
| `IcfDocument generateIcx(IcfDocument source, String sourceFileName, String sourceText, IcxOptions options)` | Since 1.2.0: explicit `IcxOptions` for the ICX v1.2 `Tags`/`Summary` features. |

---

## 2. `org.icformat.icfj.model.IcfNode` — the native data tree

Abstract base for the five node kinds: `IcfObject`, `IcfArray`, `IcfString`, `IcfNull`, `IcfMissing`. Mirrors a JSON-tree API but is dependency-free.

### Factories (static)
| Method | Description |
|---|---|
| `IcfObject object()` | New empty object. |
| `IcfArray array()` | New empty array. |
| `IcfString text(String value)` | A scalar text node (empty string allowed). |
| `IcfNode nullNode()` | Singleton explicit `null`. |
| `IcfNode missing()` | Singleton sentinel for absent lookups. |
| `IcfNode of(String value)` | `null` → `IcfNull`; otherwise `IcfString`. |

### Type checks
`getType()` → `OBJECT \| ARRAY \| STRING \| NULL \| MISSING`
`isObject()`, `isArray()`, `isString()`, `isNull()`, `isMissing()`, `isContainer()`, `isValue()`

### Navigation
| Method | Description |
|---|---|
| `IcfNode get(String field)` | Field of an object, or `null` if absent. |
| `IcfNode get(int index)` | Element of an array, or `null` if out of range. |
| `IcfNode path(String field)` | Like `get` but returns `IcfMissing` instead of `null`, so chains can't NPE. |
| `IcfNode path(int index)` | Same, for arrays. |
| `boolean has(String field)` | |
| `int size()` | Field count (object) or element count (array). |
| `boolean isEmpty()` | |
| `List<String> fieldNames()` | Object field names, in insertion order. |
| `Map<String, IcfNode> fields()` | Unmodifiable, ordered. |
| `List<IcfNode> elements()` | Unmodifiable, ordered. |

### Value access
| Method | Description |
|---|---|
| `String textValue()` | Raw string for `IcfString`; `null` for every other kind. |
| `String asText()` | Best-effort text: value for strings, `""` for null/missing/containers. |
| `String asText(String defaultValue)` | |

### Copying
| Method | Description |
|---|---|
| `IcfNode deepCopy()` | Deep copy: containers copy contents recursively (including row annotations); immutable value nodes return themselves. |

### Serialization (no external library)
| Method | Description |
|---|---|
| `String toJsonString()` | Compact JSON. |
| `String toPrettyString()` | Indented JSON. |
| `String toString()` | Same as `toJsonString()`. |

---

## 3. `IcfObject` — build & mutate (extends `IcfNode`)

All `put`/`set` methods return `this` for chaining. `putObject` and `putArray` return the **new child** so you can keep building into it.

| Method | Returns | Description |
|---|---|---|
| `set(String name, IcfNode value)` | `this` | `null` node → stored as `IcfNull`. |
| `put(String name, IcfNode value)` | `this` | Alias of `set`. |
| `put(String name, String value)` | `this` | `null` string → `IcfNull`; else `IcfString`. |
| `put(String name, long value)` | `this` | Stored as text (ICF is untyped). |
| `put(String name, double value)` | `this` | Stored as text. |
| `put(String name, boolean value)` | `this` | Stored as text. |
| `putNull(String name)` | `this` | Explicit null. |
| `putObject(String name)` | the new `IcfObject` | Adds a fresh child and descends. |
| `putArray(String name)` | the new `IcfArray` | Adds a fresh child and descends. |
| `IcfNode remove(String name)` | the removed node | |

Standard `equals` / `hashCode` based on contents **and row annotations**.

### Row annotations (spec §46–§47, since 1.1)

A data row (`IcfObject`) may carry row annotations, e.g. `!overrides`. Lazily stored — annotation-free rows pay nothing.

| Method | Description |
|---|---|
| `boolean hasRowAnnotations()` | |
| `Map<String, List<String>> getRowAnnotations()` | Annotation name (no leading `!`) → raw entry strings, in order. Empty map when absent. Unmodifiable. |
| `void addRowAnnotationEntry(String name, String entry)` | Appends one raw entry, creating the annotation if absent. |
| `List<String> declareRowAnnotation(String name)` | Ensures the annotation exists (possibly entry-less) and returns its live list. |
| `void clearRowAnnotations()` | Removes every row annotation (used by the resolved export, which bakes them into plain values). |
| `Map<String,String> getOverrides()` | The `!overrides` entries parsed as `field → value` from their `k=v` form. Ordered; empty when absent. |
| `static String ANNOTATION_OVERRIDES` | `"overrides"`. |

---

## 4. `IcfArray` — build & mutate (extends `IcfNode`)

All `add` methods return `this`. `addObject` / `addArray` return the **new child**.

| Method | Returns | Description |
|---|---|---|
| `add(IcfNode value)` | `this` | `null` → `IcfNull`. |
| `add(String value)` | `this` | `null` → `IcfNull`. |
| `add(long value)` | `this` | Stored as text. |
| `add(double value)` | `this` | Stored as text. |
| `add(boolean value)` | `this` | Stored as text. |
| `addNull()` | `this` | |
| `addObject()` | the new `IcfObject` | Appends and descends. |
| `addArray()` | the new `IcfArray` | Appends and descends. |

---

## 5. `IcfDocument` — a fully parsed (or built) ICF document

| Method | Description |
|---|---|
| `IcfMetadata getMetadata()` | |
| `IcfSchema getSchema()` | The **default** schema (the anonymous one if present, else the first one declared). Backward-compatible. |
| `IcfSchemas getSchemas()` | All schemas in the document, keyed by id (spec §7). |
| `IcfMasters getMasters()` | Master-data section (empty if absent). |
| `boolean hasMasters()` | |
| `List<IcfRecord> getRecords()` | |
| `int getRecordCount()` | |
| `IcfRecord getRecord(int index)` | |
| `IcfNode toIcfNode()` | The document's data: one record → its object; otherwise an array of records. |
| `IcfArray getRecordsAsArray()` | Always an array, regardless of record count. |
| `String toJsonString()` | Compact JSON of the data, no external library. |
| `String toPrettyString()` | Indented JSON. |
| `IcfObject getResolvedRecordData(int index)` | Since 1.1. Resolved **deep copy** of the record at `index` — see `resolveRecordData`. |
| `IcfObject resolveRecordData(IcfRecord record)` | Since 1.1 (processing model Phase 5). Deep copy of the record's data with schema `!defaults` filled into **missing** fields (defaults may add supplementary keys, spec §28) and each row's `!overrides` then applied. Empty strings / `null` literals are present and never defaulted. The parsed model is never mutated. Expressions are not evaluated. |
| `IcfObject resolveReference(IcfRecord record, String reference)` | Since 1.1 (spec §45). Resolves `"Type:Id"` record-locally first (when `Type` is in the record's `primary=` list, matching on a row's **first field**), then falls back to `getMasters().resolveReference(...)`. `null` when malformed or unresolved. |
| `static IcfObject resolvePrimaryReference(IcfObject recordData, List<String> primaryNames, String reference)` | Since 1.1. The primary-only step of the above: searches the record body for the named object(s); never consults masters. |

Constructors:
- `new IcfDocument(IcfMetadata, IcfSchema, List<IcfRecord>)` — single anonymous schema, empty masters.
- `new IcfDocument(IcfMetadata, IcfSchema, IcfMasters, List<IcfRecord>)` — single anonymous schema.
- `new IcfDocument(IcfMetadata, IcfSchemas, IcfMasters, List<IcfRecord>)` — full constructor for multi-schema documents.

---

## 6. `IcfRecord` — a single `@record` block

| Method | Description |
|---|---|
| `IcfObject getData()` | Record body as a native object. |
| `Map<String,String> getAttributes()` | Attributes from the `@record` line, in declaration order. |
| `String getAttribute(String name)` | |
| `String getId()` / `getUuid()` / `getCreated()` / `getModified()` / `getRevision()` | Shorthands for the reserved attributes (spec §38). |
| `String getChecksum()` | Since 1.1: the reserved `checksum` attribute (spec §38), or `null`. |
| `List<String> getPrimary()` | Since 1.1: the comma-split `primary=` attribute (spec §39) — the record-local primary object names, consulted before global masters in reference resolution. Empty list when absent. |
| `String getSchemaId()` | The `schema=` attribute &mdash; identifies which `@schema id=...` block this record belongs to. `null` when absent (record uses the default schema). |

Constructor: `new IcfRecord(Map<String,String> attributes, IcfObject data)`.

Attribute values may contain escaped whitespace (`note=South\ Zone` → `"South Zone"`); the parser unescapes them, the writer re-escapes on output.

---

## 6a. `IcfMasters` — the `@masters` section

Typed collection of reusable master rows (spec §13). Each type maps to an `IcfArray` of `IcfObject` rows whose fields come from the schema's `masters:` child for that type. The **first field is the primary key**.

| Method | Description |
|---|---|
| `boolean isEmpty()` / `int typeCount()` / `int totalEntryCount()` | |
| `Set<String> getTypes()` | All declared type names. |
| `boolean hasType(String typeName)` | |
| `IcfArray getType(String typeName)` | All entries for a type, or `null`. |
| `Map<String, IcfArray> asMap()` | Unmodifiable, ordered. |
| `IcfArray putType(String typeName)` | Returns the array, creating it if absent. |
| `IcfObject addEntry(String typeName)` | Appends a fresh empty entry, returns it for population. |
| `IcfObject find(String typeName, String primaryKey)` | Looks up an entry by the value of its first field. |
| `IcfObject resolveReference(String reference)` | Parses `"Type:Id"` and returns the matching entry, or `null`. Works for references held in a `@data` record **or** in another master's field (master-to-master foreign keys, spec §13). |
| `static String MASTERS_NODE_NAME` | The reserved schema container name (`"masters"`). |

---

## 7. `IcfSchema` — the schema tree

| Method | Description |
|---|---|
| `SchemaNode getRoot()` | Synthetic unnamed root whose children are the top-level nodes. |
| `Map<String,SchemaNode> getTopLevelNodes()` | Ordered, by declaration. |
| `SchemaNode getTopLevelNode(String name)` | |
| `boolean isEmpty()` | |

### `IcfSchemas` — keyed collection of schemas (spec §7 multi-schema)

Holds one `IcfSchema` per `@schema id=...` directive. The anonymous schema (a bare `@schema`) is stored under `IcfSchemas.DEFAULT_ID` (`""`).

| Method | Description |
|---|---|
| `boolean isEmpty()` / `int size()` | |
| `Set<String> ids()` | All schema ids in declaration order. |
| `boolean has(String id)` | |
| `IcfSchema get(String id)` | Returns the schema for the id, or `null`. `null` id maps to `DEFAULT_ID`. |
| `IcfSchema getDefault()` | The anonymous schema if present, otherwise the first one added. `null` only when the collection is empty. |
| `Map<String,IcfSchema> asMap()` | Unmodifiable, ordered. |
| `IcfSchema add(String id, IcfSchema schema)` | Stores `schema` under `id`. Returns the stored schema. |
| `IcfSchema getOrCreate(String id)` | Returns the schema, creating an empty one if absent. |
| `static String DEFAULT_ID` | `""` — the id of an `@schema` declared without `id=`. |

### `SchemaNode`
A schema node is one of:
- **Container** — has `getChildren()`; maps to a nested JSON object.
- **Leaf object** — no children, has scalar `getFields()`; filled by a single `= row`.
- **Leaf collection** (`Name[]:`) — `isCollection() == true`; filled by zero-or-more `= rows` → array.

| Method | Description |
|---|---|
| `String getName()` / `setName(String)` | |
| `boolean isCollection()` / `setCollection(boolean)` | |
| `boolean isLeaf()` | True iff `getChildren()` is empty. |
| `List<String> getFields()` / `setFields(List<String>)` | Declared field names, in order. |
| `Map<String, SchemaNode> getChildren()` | Unmodifiable view. |
| `SchemaNode getChild(String name)` | |
| `boolean hasChild(String name)` | |
| `void addChild(SchemaNode child)` | |

Since 1.1 a node also carries **schema annotations** (spec §25–§32):

| Method | Description |
|---|---|
| `boolean hasAnnotations()` | |
| `Map<String, List<String>> getAnnotations()` | Annotation name (no leading `!`) → raw entry strings, in declaration order. The round-trip source of truth. Unmodifiable. |
| `List<String> getAnnotation(String name)` | One annotation's raw entries (empty list when absent). |
| `void addAnnotationEntry(String name, String entry)` | Appends one raw entry, creating the annotation if absent (repeated blocks merge). |
| `List<String> declareAnnotation(String name)` | Ensures the annotation exists (possibly entry-less) and returns its live list. |
| `List<String> getIndexes()` | `!indexes` entries, e.g. `["empid", "department+empid"]` (spec §27). |
| `Map<String,String> getDefaults()` | `!defaults` parsed as `field → value` from `k=v` entries (spec §28). |
| `Map<String,List<String>> getConstraints()` | `!constraints` parsed as `field → keywords` from `field:keyword` entries (spec §29). |
| `Map<String,String> getExpressions()` | `!expressions` parsed as `field → expression`; the first `=` splits (spec §30). Never evaluated by the library. |
| `static String ANNOTATION_INDEXES / ANNOTATION_DEFAULTS / ANNOTATION_CONSTRAINTS / ANNOTATION_EXPRESSIONS` | The four standard annotation names. |

Malformed entries (a standard annotation entry missing its `=`/`:`) are skipped by the parsed views but preserved in `getAnnotations()`.

---

## 8. `IcfMetadata` — the `@`-directives

Backed by an ordered map of `name → value` (no leading `@`). Section markers (`@schema`, `@data`, `@record`) are **not** stored here.

| Method | Description |
|---|---|
| `void put(String name, String value)` | Sets a `@directive`. |
| `String get(String name)` | |
| `boolean has(String name)` | |
| `Map<String,String> asMap()` | All `@directives`, unmodifiable, ordered. |
| `void putUserMetadata(String name, String value)` | Adds an entry to the `@metadata` user section (spec §5). |
| `String getUserMetadata(String name)` | |
| `boolean hasUserMetadata(String name)` / `boolean hasUserMetadata()` | |
| `Map<String,String> userMetadataAsMap()` | All `@metadata` entries, unmodifiable, ordered. |
| `String getKind()` | The `@kind` directive (`"icf"` or `"icx"`). `null` when not declared; the writer defaults emitted output to `@kind icf`. |
| `String getRecords()` | Raw value of the `@records` directive (total record count, as a string). |
| `Integer getRecordsAsInt()` | `@records` parsed as an integer, or `null` when absent / non-numeric. |
| `String getVersion()` / `getEncoding()` / `getSpecification()` | |
| `String getSchemaUrl()` / `getNamespace()` / `getVendor()` | |
| `String getGenerator()` / `getCreated()` / `getModified()` / `getChecksum()` / `getRevision()` | |
| `String getHashMethod()` | The `@hashmethod` directive (checksum algorithm). `null` when absent; defaults to `DEFAULT_HASH_METHOD` (`"sha256"`). `md5`/`crc32` built in; `crc32c`/`xxh3` reserved for the extension point. |
| `String getIndex()` | The `@index` directive (associated ICX filename, ICF spec §13). |
| `String getSource()` | ICX-only: the `@source` directive (associated ICF filename). |
| `String getSourceRevision()` | ICX-only: the `@sourcerevision` directive (the ICF revision the index was built from, ICX spec §4). |
| `String getSourceChecksum()` | ICX-only: the `@sourcechecksum` directive (ICF content checksum, excluding metadata; mirrors the ICF's `@checksum`). |
| `String getSourceFileChecksum()` | ICX-only: the `@sourcefilechecksum` directive (full-file ICF checksum, including metadata). |
| `String getSourceBytes()` | ICX-only (v1.2 §5): the `@sourcebytes` directive — UTF-8 byte length of the source ICF file (staleness check). Raw string; `null` when absent. |
| `char getDelimiterChar()` | Resolves `@delimiter` (`comma`, `tab`, `semicolon`, `pipe`, `space`, or a single char). Defaults to `,`. |
| `char getEscapeChar()` | Resolves `@escape` (`backslash` or a single char). Defaults to `\\`. |
| `static char resolveDelimiter(String)` / `resolveEscape(String)` | Standalone resolvers. |

Constants: `DEFAULT_DELIMITER = ','`, `DEFAULT_ESCAPE = '\\'`, `DEFAULT_HASH_METHOD = "sha256"`.

---

## 9. Validation results

### `ValidationResult`
| Method | Description |
|---|---|
| `boolean isValid()` | True when there are no `ERROR`-severity messages. |
| `boolean hasWarnings()` | |
| `List<ValidationMessage> getMessages()` | All diagnostics, in order. |
| `List<ValidationMessage> getErrors()` | |
| `List<ValidationMessage> getWarnings()` | |

### `ValidationMessage`
| Method | Description |
|---|---|
| `Severity getSeverity()` | `ERROR` or `WARNING`. |
| `String getCode()` | Stable machine-readable code (e.g. `FIELD_COUNT_MISMATCH`). |
| `String getMessage()` | Human-readable detail. |
| `int getLine()` | 1-based source line, or `0` when not tied to a line. |

### `Severity`
Enum: `ERROR`, `WARNING`.

#### Common diagnostic codes
`NO_SCHEMA`, `EMPTY_SCHEMA`, `NO_DATA`, `STRAY_LINE`, `TAB_INDENT`,
`UNEXPECTED_SCHEMA_LINE`, `FIELD_LIST_WITHOUT_OWNER`, `DUPLICATE_FIELD_LIST`,
`DUPLICATE_NODE`, `EMPTY_NODE_NAME`, `UNCLOSED_FIELD_LIST`,
`UNEXPECTED_DATA_LINE`, `ROW_WITHOUT_OWNER`, `ROW_ON_CONTAINER`,
`CHILD_IN_COLLECTION`, `UNKNOWN_NODE`, `MULTIPLE_ROWS_FOR_OBJECT`,
`MISSING_SCHEMA_FIELDS`, `FIELD_COUNT_MISMATCH`,
`RECORD_OUTSIDE_DATA`, `IMPLICIT_RECORD`, `ATTRIBUTE_WITHOUT_VALUE`,
`MASTERS_BEFORE_SCHEMA`, `UNKNOWN_MASTER_TYPE`, `ROW_WITHOUT_MASTER_TYPE`,
`UNEXPECTED_MASTERS_LINE`, `UNRESOLVED_MASTER_REFERENCE`,
`UNEXPECTED_METADATA_LINE`, `EMPTY_METADATA_KEY`, `METADATA_AFTER_SCHEMA`,
`DUPLICATE_SCHEMA_ID`, `UNKNOWN_SCHEMA_ID`,
`UNCLOSED_TEXT_BLOCK`, `TEXT_BLOCK_WITHOUT_OWNER`,
`UNSUPPORTED_MAJOR_VERSION`, `HIGHER_MINOR_VERSION`.

#### Diagnostic codes new in 1.1

| Code | Severity | Trigger |
| --- | --- | --- |
| `RESERVED_OBJECT_NAME` | WARNING | schema node named like a reserved directive — every document kind, including ICX (ICX 1.1 §4) |
| `UNKNOWN_ANNOTATION` | WARNING | non-namespaced, non-standard annotation name (still stored) |
| `ANNOTATION_WITHOUT_OWNER` | ERROR | `!x:` in `@schema` with no enclosing object |
| `ANNOTATION_AFTER_CHILDREN` | WARNING | annotation after child objects (spec §22 order; still stored) |
| `MALFORMED_ANNOTATION_ENTRY` | WARNING | standard-annotation entry missing its `=`/`:` (raw entry preserved) |
| `ROW_ANNOTATION_WITHOUT_ROW` | ERROR | `!x:` in `@data`/`@masters` with no preceding row |
| `PRIMARY_OBJECT_NOT_FOUND` | WARNING | `primary=` names an object absent from the record body |
| `UNRESOLVED_PRIMARY_REFERENCE` | WARNING | primary-typed reference that resolves neither locally nor via masters |
| `REQUIRED_FIELD_MISSING` | WARNING | `required` constraint violated (per offending row) |
| `UNIQUE_CONSTRAINT_VIOLATION` | WARNING | `unique` constraint violated (second and later occurrences) |
| `UNKNOWN_CONSTRAINT` | WARNING | constraint keyword other than `required`/`unique` (still preserved) |
| `WRONG_ROW_MARKER` | WARNING | `-` row on a singleton / `=` row on a collection (parses unchanged) |
| `COMPACT_COLLECTION_SYNTAX` | WARNING | compact object syntax on a collection (still parsed as one row) |

`HIGHER_MINOR_VERSION` now fires at `@version 1.2` and above (no longer at `1.1`).

A failed annotation opener (`ANNOTATION_WITHOUT_OWNER` / `ROW_ANNOTATION_WITHOUT_ROW`) consumes its subsequent entry rows into a discarded sink, so a single root cause never cascades into secondary `UNEXPECTED_SCHEMA_LINE` / `ROW_WITHOUT_OWNER` diagnostics — one diagnostic per root cause, uniform across the icfj/icfpy/icf.js implementations.

---

## 10. Writer customization

### `IcfWriter`
| Method | Description |
|---|---|
| `new IcfWriter()` / `new IcfWriter(WriterOptions options)` | |
| `String writeToString(IcfDocument document)` | |
| `String writeToString(IcfNode data)` | Infers a schema if needed. |
| `void write(IcfDocument document, Appendable out)` | |
| `void write(IcfNode data, Appendable out)` | |

### `WriterOptions` (fluent setters return `this`)
| Method | Description |
|---|---|
| `static WriterOptions defaults()` | |
| `int getIndentWidth()` / `WriterOptions indentWidth(int)` | Default `2`. |
| `String getNewline()` / `WriterOptions newline(String)` | Default `"\n"`. |
| `String getScalarArrayField()` / `WriterOptions scalarArrayField(String)` | Synthesized field name for collections whose elements are scalars (ICF has no scalar arrays). Default `"value"`. |
| `boolean isTextBlocksEnabled()` / `WriterOptions textBlocksEnabled(boolean)` | When `true` (default), single-value rows whose value contains a newline are emitted as preformatted text blocks (`<<TAG ... TAG>>`, spec §18) instead of `=`-rows with escaped `\n`. |
| `String getTextBlockTag()` / `WriterOptions textBlockTag(String)` | Tag identifier used in emitted text blocks. Default `"TEXT"`. If the value already contains a matching `TAG>>` line, the writer falls back to the escaped-`\n` form to avoid collision. |
| `boolean isComputeChecksumEnabled()` / `WriterOptions computeChecksum(boolean)` | When `true` (default `false`), the writer computes and emits a fresh `@checksum` over the canonical content (spec §19), using the document's `@hashmethod`, replacing any stored value. When the method is unregistered, no checksum is emitted. |

### `SchemaInference`
| Method | Description |
|---|---|
| `new SchemaInference(String scalarArrayField)` | |
| `IcfSchema infer(IcfNode recordRoot)` | Throws `IcfWriteException` on shapes ICF can't represent (e.g. an object mixing scalar fields with child objects/arrays). |

### `IcxGenerator`
| Method | Description |
|---|---|
| `new IcxGenerator()` | Stateless; safe to share. |
| `IcfDocument generate(IcfDocument source)` | Builds an ICX `IcfDocument` with empty positional fields. |
| `IcfDocument generate(IcfDocument source, String sourceFileName)` | Adds `@source <filename>` to the ICX metadata. |
| `IcfDocument generate(IcfDocument source, String sourceFileName, String sourceText)` | Re-scans `sourceText` to populate `Line`, `Offset`, `Size`, and per-record `Checksum`; also emits `@sourcebytes`. |
| `IcfDocument generate(IcfDocument source, String sourceFileName, String sourceText, IcxOptions options)` | Since 1.2.0: explicit ICX v1.2 `Tags`/`Summary` options (`null` = defaults). |
| `static String joinTags(List<String> tags)` / `joinTags(List<String>, char escapeChar)` | Joins tags into a `Tags` cell (ICX v1.2 §7): `+`-joined; a literal `+` or the escape char inside a tag is escaped. Default escape `\`. |
| `static List<String> splitTags(String cell)` / `splitTags(String, char escapeChar)` | Inverse of `joinTags`; `""` → empty list. |

Master indexes mirror the source's master types one-for-one. Record indexes are grouped by record type, picked in this order: the `schema=` record attribute (spec §11 multi-schema), then the legacy `type=` attribute, then the first top-level node name, then `"record"`. Each row carries the six fields in `INDEX_FIELDS`: `RecordID, UUID, Line, Offset, Size, Checksum`.

Schema shape of generated ICX: all types (masters and record types alike) are emitted as top-level collections in a single anonymous schema — the explicit per-type style of ICX 1.1 §6, which never uses a reserved name, so generated ICX parses back warning-free. Master rows are written with the `-` prefix. Generated documents declare `@version 1.1`.

Checksum metadata (ICX spec §4): the generator emits `@hashmethod`, reusing the source ICF's `@hashmethod` when present and otherwise defaulting to `sha256`. When the source ICF declares a `@checksum`, that value is copied to the ICX's `@sourcechecksum`; otherwise `@sourcechecksum` is computed over the source's canonical content (the `@schema`/`@masters`/`@data` sections of the re-serialized document, ICF spec §19). When the literal source text is supplied to `generate(...,sourceText)`, `@sourcefilechecksum` is computed over the whole file, and each record-index `Checksum` is computed over the record body — all using the chosen `@hashmethod`. If the method is unregistered (e.g. reserved `crc32c`/`xxh3` without a provider), these computed fields are left empty. The ICX's own `@checksum` is populated at serialization time, not here: write the generated ICX with `new IcfWriter(WriterOptions.defaults().computeChecksum(true))` to emit it.

Constants: `static List<String> INDEX_FIELDS`, `static String SCHEMA_ATTRIBUTE` (`"schema"`), `static String RECORD_TYPE_ATTRIBUTE` (`"type"`), `static String DEFAULT_ICX_VERSION` (`"1.2"` — the ICX spec version declared on generated documents), `static String TAGS_FIELD` (`"Tags"`), `static String SUMMARY_FIELD` (`"Summary"`), `static String SUMMARY_ATTRIBUTE` (`"summary"`).

**Tags & summaries (ICX v1.2 §7–§8).** The generator harvests every field value shaped `Type:Id` whose type is a declared master type of the **source** document as a tag — for record rows (whole record body) and master rows alike (a master→master FK becomes a tag); de-duplicated, order preserving. `Summary` comes from the `IcxOptions.summaryProvider` when it returns non-null, else the record's `summary=` attribute (master entries always empty). Each optional column is appended to every index type's field list only when at least one row in the document has content; all rows then carry a (possibly empty) cell. Sources with no references and no summaries keep the plain six-field layout.

### `IcxOptions` (fluent setters return `this`)
| Method | Description |
|---|---|
| `static IcxOptions defaults()` | |
| `boolean isHarvestTagsEnabled()` / `IcxOptions harvestTags(boolean)` | Harvest typed master references as `Tags` (default `true`). |
| `Function<IcfRecord,String> getSummaryProvider()` / `IcxOptions summaryProvider(...)` | Supplies the `Summary` for a record; non-null result wins over the `summary=` attribute. `@data` records only. |
| `Function<IcfRecord,List<String>> getTagProvider()` / `IcxOptions tagProvider(...)` | Supplies additional application tags, appended after the harvested ones (de-duplicated). `@data` records only. |

### `Checksums` (`org.icformat.icfj.checksum`)
Computes self-describing checksum strings (`"<method>:<hex>"`) honoring `@hashmethod`, backed by a process-wide, thread-safe **registry** of hash methods. `sha256`, `md5`, and `crc32` are registered out of the box (JDK-only); applications register more — including the reserved `crc32c`/`xxh3` names or custom methods — via `register`.

| Member | Description |
|---|---|
| `static void register(String method, HashFunction function)` | Registers (or replaces) a method; name matched case-insensitively. Throws `IllegalArgumentException` on a blank name or null function. |
| `static boolean unregister(String method)` | Removes a registered method; returns whether one was removed. |
| `static Set<String> supportedMethods()` | The currently registered (computable) method names, sorted, unmodifiable. |
| `static boolean isSupported(String method)` | True when `method` is registered (and thus computable). |
| `static boolean isRecognized(String method)` | True when `method` is registered **or** a reserved spec name (`crc32c`, `xxh3`). |
| `static String compute(String method, byte[] data)` | Computes `"<method>:<hex>"` over all bytes. Throws `IllegalArgumentException` when `method` is not registered. |
| `static String compute(String method, byte[] data, int offset, int length)` | As above, over a byte range. |

`HashFunction` (functional interface): `byte[] digest(byte[] data, int offset, int length)` — returns the raw digest bytes; `Checksums` hex-encodes them and prepends the method name.

Constants: `SHA256`/`MD5`/`CRC32` (registered by default), `CRC32C`/`XXH3` (reserved, not registered by default), `Set<String> BUILT_IN`, `Set<String> RESERVED`.

```java
Checksums.register("crc32c", (data, off, len) -> myCrc32c(data, off, len)); // returns digest bytes
Checksums.compute("crc32c", payload); // -> "crc32c:...."  (and IcxGenerator now computes it too)
```

---

## 11. Lower-level parser API

### `IcfParser`
| Method | Description |
|---|---|
| `ParseResult parse(String text)` | Resilient: always returns a best-effort document plus every diagnostic. Stateless / thread-safe. Strips a leading UTF-8 BOM. |
| `static int SUPPORTED_MAJOR_VERSION` / `SUPPORTED_MINOR_VERSION` | Highest ICF spec version this parser implements (currently `1.1`). Higher major triggers `UNSUPPORTED_MAJOR_VERSION` error; higher minor triggers `HIGHER_MINOR_VERSION` warning (spec §74). |

### `ParseResult`
| Method | Description |
|---|---|
| `IcfDocument getDocument()` | |
| `List<ValidationMessage> getMessages()` | |

### `IcfValidator`
| Method | Description |
|---|---|
| `ValidationResult validate(String text)` | |

### `IcfEscaper` (static helpers)
| Method | Description |
|---|---|
| `List<String> splitAndUnescape(String raw, char delimiter, char escape)` | Splits on unescaped delimiters and unescapes each cell. |
| `List<String> splitRaw(String raw, char delimiter, char escape)` | Splits only; cells retain escape sequences. |
| `String unescape(String field, char escape)` | Resolves `\n \t \r` and `\<char>` sequences. |
| `String escape(String value, char delimiter, char escape)` | Conservative escape (names / field lists): includes `[ ] : = @ #`. |
| `String escapeValue(String value, char delimiter, char escape)` | Minimal escape for row values: only delimiter, escape char, and `\n \t \r`. |
| `String escapeAttribute(String value, char escape)` | For `@record` attribute values: escapes whitespace and the escape char. |

---

## 12. Exceptions

All unchecked.

| Class | Thrown when |
|---|---|
| `IcfException` (base) | — |
| `IcfParseException extends IcfException` | `Icf.parse(...)` is called on text with error-level diagnostics. Carries `getMessages()`. |
| `IcfWriteException extends IcfException` | The writer is given a structure ICF cannot represent: an object mixing scalar and container fields, a mixed-type collection, a row whose value is itself a container, **or (since 1.0.1) a record's shape disagreeing with the schema's declared kind** &mdash; a collection node receives non-array data, or a container node receives non-object data. Pre-1.0.1 the shape-mismatch case silently emitted an empty section. |

---

## ICF semantics worth knowing

- **Untyped values.** ICF v1 stores everything as text. `put("qty", 100L)` becomes the string `"100"`. Parsed numbers are also strings.
- **`null` vs empty.** A bare `null` literal in a row becomes `IcfNull`; an empty cell becomes an `IcfString("")`. They are distinct.
- **Escaping is context-sensitive.** Inside a row value, only the delimiter, escape char, and `\n \t \r` are escaped &mdash; so `Vendor:VEN001` and `vendor@example.com` round-trip verbatim. Names and field-list entries get the conservative escape (`[ ] : = @ #` too). Record attribute values escape whitespace via `\<space>`. The parser reverses all three. See the three `IcfEscaper` methods.
- **Collections.** `Name[]:` in the schema → `IcfArray` of `IcfObject` rows. There is no scalar array in ICF — scalar arrays you build are written using a synthesized single field (see `WriterOptions.scalarArrayField`).
- **Mixed objects.** An object cannot hold both scalar fields and child objects/arrays at the same level; the writer rejects this with `IcfWriteException`. Wrap the scalar fields in their own child object.
- **Record attributes** (spec §38) — `@record id=D001 note=South\ Zone`. Values may contain escaped whitespace via the configured escape character; the parser unescapes, the writer re-escapes. Reserved names: `id`, `uuid`, `created`, `modified`, `revision`, `schema`, and (since 1.1) `checksum` and `primary`.
- **`@metadata` section** (spec §5) — optional, appears before the first `@schema`. Holds arbitrary user `key: value` entries (note: colon syntax, not the `@key value` directive form). Accessed via `IcfMetadata.userMetadataAsMap()` and friends; does not participate in schema validation.
- **Multiple schemas** (spec §7) — `@schema id=Invoice`, `@schema id=Vendor`. Records pick one via `@record schema=Invoice id=…`; records without `schema=` use the document's default schema (the anonymous one, else the first declared).
- **Preformatted text blocks** (spec §18) — `<<TAG` opens a verbatim block ending at `TAG>>` at the same indent. Reserved characters (`@`, `#`, `:`, `,`, …) carry no special meaning inside. Tags are case-sensitive and must be alone on their lines. A block stands in for a leaf node's `= row` and produces a single value (filling the leaf's only field, or `field1` if the schema declares none). The parser strips the opening tag's indentation prefix from each content line so values round-trip cleanly; the writer auto-emits text blocks for single-value rows whose value contains newlines (controlled by `WriterOptions.textBlocksEnabled` / `textBlockTag`).
- **Master data** (spec §13) — appears between schemas and `@data`. Two styles both work: the legacy `masters:` container inside any schema, or the new style (spec §20) where master types are declared as top-level collections inside their own `@schema id=Masters` block. The data section is flat: `Type:` followed by rows. Master references in values follow `Type:Id` (e.g. `Vendor:VEN001`) and stay as plain strings — `IcfMasters.resolveReference(...)` resolves them on demand. A master row may itself reference another master via the same `Type:Id` syntax in one of its fields (a foreign key). The parser records every `Type:Id`-shaped value (in `@masters` and `@data`) and, in a final pass, emits a non-fatal `UNRESOLVED_MASTER_REFERENCE` **warning** when the prefix is a declared master type but the reference resolves to no record. Values whose prefix is not a declared master type (emails, URLs, times) are left alone.
- **Row markers** (spec §9) — `=` for **single-row objects**, `-` for **collection rows**. The parser accepts either in any data context; the writer picks the right marker from the schema's `isCollection()` flag for that node. Single-object master types (declared `Name:`) emit `=` rows; collection master types (`Name[]:`) emit `-` rows.
- **Compact Object Syntax** (spec §12) — `Vendor:VEN001, ABC Traders, Coimbatore` is equivalent to `Vendor:` followed by `= VEN001, ABC Traders, Coimbatore`. There must be no whitespace before the colon; the name (or the part before the first unescaped `:`) must contain no spaces or tabs. Works on both leaf object and collection schemas; for collections it appends one element.
- **UTF-8 BOM** — a leading U+FEFF is silently stripped from the input.
- **Version compatibility** (spec §74) — the parser supports up to ICF `1.1`. Higher major versions raise `UNSUPPORTED_MAJOR_VERSION` (error); higher minor versions raise `HIGHER_MINOR_VERSION` (warning) and parsing continues. **Exception (ICX 1.2 §14):** the gate is skipped entirely for `@kind icx` documents — their `@version` is the ICX spec version, not the ICF language version. When round-tripping a parsed document the writer keeps the document's own `@version` verbatim; the default header for programmatically built nodes declares `@version 1.1`.
- **Schema annotations** (spec §25–§32, since 1.1) — `!name:` lines inside `@schema` attach to the immediately enclosing object, after its field list and before its children. Entries follow on `=` rows (with multiline continuation and comma splitting) or inline after the colon (`!indexes: empid` compact form). Repeated blocks of the same name merge. The writer re-emits them (field list → annotations → children); round-trips preserve all annotations.
- **Row annotations** (spec §46–§47, since 1.1) — `!overrides:` (or a namespaced name) in `@data`/`@masters` binds to the immediately preceding row (`-`/`=` row, compact object, or text block). Entries are `k=v` assignments; the writer re-emits them right after their row.
- **Primary objects** (spec §39/§45, since 1.1) — `@record ... primary=employee,designation` marks record-local master objects. References resolve primary-first, then global masters (`IcfDocument.resolveReference(record, ref)`); the parser's referential-integrity pass is record-aware: a primary-typed reference that resolves locally suppresses the master check; one that resolves nowhere warns `UNRESOLVED_PRIMARY_REFERENCE`.
- **Multiline value rows** (spec §59–§60, since 1.1) — a `=`/`-` row, compact object, or annotation entry row whose content ends with a trailing unescaped delimiter becomes *pending*. A line is a continuation segment only when **both** hold: it is indented **strictly deeper** than the line that started the row (spec §59: continuation lines align beneath the first value), and it is **not structural** (does not start with `@`, `=`, `-`, `!`, `[`, `<<`, and does not end with an unescaped `:`). Any other line closes the pending row (no diagnostic) and is processed normally — so v1.0 documents with trailing empty cells keep their exact meaning. Blank lines inside a pending row are skipped; the first continuation line not ending with a trailing delimiter is the final segment. The writer always emits single-line rows (a permitted normalization, spec §61). This combined rule is uniform across icfj, icfpy and icf.js.
- **Constraint validation** (spec §29/§65, since 1.1) — `!constraints` entries have the form `field:keyword`. `required` (present, non-empty) and `unique` (no duplicates; absent/empty/null skipped) are validated over every row bound to the schema node across the whole document — masters rows of the matching type plus every record's rows. All constraint diagnostics are warnings; a document never becomes invalid through constraints.
- **Reserved object names** (ICF spec §9 / ICX spec §4, since 1.1) — naming a schema object/collection after a reserved directive (`kind`, `version`, ..., `record`; exact lowercase match) warns `RESERVED_OBJECT_NAME` in **every** document kind. The legacy ICF `masters:` container and ICX 1.0's shared `index[]` structure both trigger the (non-fatal) warning but parse exactly as before; ICX 1.1 renames the shared structure to `recordindex[]`.
- **ICX `Tags` cells and referential integrity** (ICX 1.2 §7) — a `Tags` cell joins typed references with `+` (`Vendor:V001+Project:P001`). The value is resolved **whole first** (a master ID may itself contain `+`); when the whole fails to resolve — or its prefix is not a declared type at all (`X:1+Vendor:V9`) — and it contains an unescaped `+`, the integrity pass validates each joined tag individually (bare keyword tags are skipped), so tagged ICX documents round-trip diagnostic-free. Applies in every document kind. Use `IcxGenerator.joinTags`/`splitTags` for the cell encoding.
- **ICX shared `recordindex[]:` schema** (ICX 1.1 spec §6) — when a `@masters` or `@data` type isn't declared in the schema, the parser falls back to a top-level `recordindex` / `recordindex[]` declaration and reuses its fields, then to the legacy ICX 1.0 `index` / `index[]` name. Lets externally-produced ICX files with the shared-schema layout parse without explicit per-type schemas.
- **`@kind` directive** — `@kind icf` or `@kind icx` identifies the file's format. The writer always emits `@kind` as the **first** directive (defaulting to `"icf"` when the document carries no kind). `IcxGenerator` sets `@kind icx` automatically. Duplicate emission is avoided when the source already declared one.
- **`@records` directive** — total record count. The writer auto-computes and emits the directive from `document.getRecords().size()`, except when the metadata carries an explicit `@records` value (in which case that value is honored — this is how `IcxGenerator` declares total index entries, since the ICX document is a single ICF record). Accessed via `IcfMetadata.getRecords()` / `getRecordsAsInt()`.
