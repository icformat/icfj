# icfj

**A zero-dependency Java library to parse, validate, build, write, and convert Indent Comma Format (ICF) files** — and to generate their ICX companion indexes.

[![Maven Central](https://img.shields.io/maven-central/v/org.icformat/icfj.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/org.icformat/icfj)
[![Java 11+](https://img.shields.io/badge/Java-11%2B-blue.svg)](#requirements)
[![No runtime dependencies](https://img.shields.io/badge/runtime%20deps-none-brightgreen.svg)](#design)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

> Indent Comma Format (ICF) is a compact, schema-driven, human-readable hierarchical data format — the compactness of CSV, the readability of YAML, and the hierarchy of JSON/XML, with line-oriented streaming. See the format specification at **[icformat.org](https://icformat.org)**.

**icfj 1.2.0 implements ICF specification v1.1 and ICX specification v1.2**: schema annotations (`!indexes`, `!defaults`, `!constraints`, `!expressions`), row annotations (`!overrides`), record-local primary objects (`primary=`), multiline value rows, constraint validation, a defaults+overrides resolution API, a resolved export (`writeResolved`), and ICX `Tags`/`Summary` index generation — fully backward compatible with v1.0 documents.

---

## What is ICF?

An ICF document declares a hierarchy of named nodes **once** (a schema), then stores records **positionally** as rows of comma-separated values. This minimizes repeated field names, keeping files small and fast to parse while staying easy to read and diff.

```text
@kind icf
@version 1.1

@schema

Invoice:
  [InvoiceNo, Date, Amount]

@data

@record id=INV001
Invoice:
  = INV-2026-001, 2026-06-01, 14500.00
```

`icfj` mirrors the format in three aligned layers — an in-memory **model**, a resilient **parser**, and a schema-driven **writer** — exposed through a single `Icf` facade.

## Features

- **Parse** ICF text/files into a navigable, JSON-tree-style model (`IcfObject`, `IcfArray`, `IcfString`, `IcfNull`).
- **Resilient parsing** — collects diagnostics and returns a best-effort document instead of throwing on content errors.
- **Validate** documents and inspect errors/warnings with stable diagnostic codes.
- **Build** documents programmatically with a fluent API.
- **Write** back to faithful, round-trip-stable ICF text.
- **Multiple schemas**, **master data** with `Type:Id` references, **record attributes**, **compact object syntax**, **multiline value rows**, and **preformatted text blocks** (`<<TAG ... TAG>>`).
- **Spec v1.1 annotations** — schema annotations (`!indexes`, `!defaults`, `!constraints`, `!expressions`) and row annotations (`!overrides`), with a resolution API (`getResolvedRecordData`) that applies defaults and overrides on a deep copy.
- **Primary objects** (`primary=`) — record-local masters resolved before global masters (`document.resolveReference(record, "employee:2")`).
- **Constraint validation** — `required` / `unique` constraints checked across masters and records (warnings, never errors).
- **ICX index generation** — build the companion index as an `IcfDocument`, per ICX spec v1.2: auto-harvested `Tags` (typed master references), `Summary` from an attribute or provider, `@sourcebytes`, `recordindex[]` shared schema (legacy `index[]` accepted with a warning), and `joinTags`/`splitTags` helpers.
- **Resolved export** — `Icf.writeResolved(doc)` writes a copy with `!defaults`/`!overrides` baked into plain fields and every annotation dropped.
- **Checksums** — `@hashmethod`-driven checksums (`sha256`/`md5`/`crc32` built in, pluggable registry for more) at generation time and write time.
- **Zero runtime dependencies** — the model and JSON output are pure Core Java.

## Requirements

- **JDK 11+** (the build targets Java 11 bytecode; developed/tested on Temurin 21).
- **Maven 3.9+**.

## Installation

icfj is published on **Maven Central** — just add the dependency:

```xml
<dependency>
    <groupId>org.icformat</groupId>
    <artifactId>icfj</artifactId>
    <version>1.2.0</version>
</dependency>
```

Gradle:

```groovy
implementation 'org.icformat:icfj:1.2.0'
```

### Build from source

```bash
mvn clean install                       # build + install to your local repository
mvn test                                # compile + run all tests
mvn -Dtest=IcfWriterTest test           # a single test class
mvn package                             # build the jar only
```

## Quick start

All input is read as UTF-8. `Icf` is the only entry point most code needs.

### Parse and navigate

```java
import org.icformat.icfj.Icf;
import org.icformat.icfj.IcfDocument;

IcfDocument doc = Icf.parse(Paths.get("invoice_archive.icf"));

String no = doc.getRecord(0).getData()
               .path("Invoice").path("InvoiceNo").asText();   // safe chaining

String json = doc.toPrettyString();                           // JSON view of the data
```

### Validate

```java
import org.icformat.icfj.validation.ValidationResult;

ValidationResult result = Icf.validate(icfText);
if (!result.isValid()) {
    result.getErrors().forEach(System.out::println);
}
boolean ok = Icf.isValid(icfText);
```

### Build and write

```java
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;

IcfObject invoice = IcfNode.object();
invoice.putObject("Invoice")
       .put("InvoiceNo", "INV-2026-001")
       .put("Date", "2026-06-01")
       .put("Amount", "14500.00");

String icf = Icf.write(invoice);            // infers a schema and serializes
```

### Generate an ICX index

```java
IcfDocument icx = Icf.generateIcx(doc, "invoice_archive.icf", icfText);
String icxText = Icf.write(icx);            // ICX is itself an IcfDocument
```

### Write with a computed checksum

```java
// Emits a fresh @checksum over the canonical content (spec §19),
// using the document's @hashmethod (default sha256).
String icfWithChecksum = Icf.writeWithChecksum(doc);
```

Custom hash methods can be registered:

```java
import org.icformat.icfj.checksum.Checksums;

Checksums.register("crc32c", (data, off, len) -> myCrc32c(data, off, len)); // returns digest bytes
```

## The model at a glance

| Type | Role |
|---|---|
| `IcfNode` | Abstract base; `path(...)` returns `IcfMissing` for safe chaining; `toJsonString()`/`toPrettyString()`. |
| `IcfObject` / `IcfArray` | Container nodes with fluent `put`/`add` builders. |
| `IcfString` / `IcfNull` / `IcfMissing` | Scalar, explicit null, and absent-lookup sentinel (`null` ≠ empty string). |
| `IcfSchema` / `IcfSchemas` / `SchemaNode` | The schema DOM (one or more keyed schemas). |
| `IcfMasters` | Master data with primary keys and `Type:Id` resolution. |
| `IcfMetadata` | Directives (`@`-lines) and the user `@metadata` section. |
| `IcfDocument` / `IcfRecord` | The parsed document and its records. |

## Design

- **Schema-driven.** Declare the hierarchy once; store records positionally.
- **Leaf XOR container.** A node either has children (a container) or scalar fields (a leaf) — never both.
- **Resilient parser.** `IcfParser` never throws on content errors; the `Icf` facade decides whether to surface them as `IcfParseException`.
- **Zero runtime dependencies.** No JSON/XML/CSV library in the core.

## Documentation

- **[DOCUMENTATION.md](DOCUMENTATION.md)** — the canonical public-API reference.
- **[CLAUDE.md](CLAUDE.md)** — architecture notes and format gotchas for contributors.
- **Format spec** — [icformat.org](https://icformat.org).

## Project layout

```
src/main/java/org/icformat/icfj/
  Icf.java                 facade (parse / validate / write / generateIcx / writeWithChecksum)
  IcfDocument, IcfRecord
  model/                   the data + schema DOM
  parser/                  IcfParser, IcfEscaper, ParseResult
  validation/              IcfValidator, ValidationResult, ...
  writer/                  IcfWriter, WriterOptions, SchemaInference, IcxGenerator
  checksum/                Checksums (hash-method registry)
```

## License

Released under the [MIT License](LICENSE). Copyright © 2026 icformat (Edison Williams).
