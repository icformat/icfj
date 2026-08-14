package org.icformat.icfj.parser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.icformat.icfj.IcfDocument;
import org.icformat.icfj.IcfRecord;
import org.icformat.icfj.model.IcfArray;
import org.icformat.icfj.model.IcfMasters;
import org.icformat.icfj.model.IcfMetadata;
import org.icformat.icfj.model.IcfNode;
import org.icformat.icfj.model.IcfObject;
import org.icformat.icfj.model.IcfSchema;
import org.icformat.icfj.model.IcfSchemas;
import org.icformat.icfj.model.SchemaNode;
import org.icformat.icfj.validation.Severity;
import org.icformat.icfj.validation.ValidationMessage;

/**
 * Parses ICF text into an {@link IcfDocument}, collecting diagnostics as it goes.
 *
 * <p>Data is built into the library's native {@link IcfNode} tree &mdash; no
 * external JSON/XML/CSV library is involved in parsing or storage.
 *
 * <p>The parser is resilient: it records {@link Severity#ERROR} / {@link Severity#WARNING}
 * messages and continues on a best-effort basis rather than aborting. The
 * {@link org.icformat.icfj.Icf} facade decides whether the presence of errors
 * should surface as an exception.
 *
 * <p>Instances are stateless and therefore thread-safe; per-parse state lives in
 * a private {@link Job}.
 */
public final class IcfParser {

    private static final String NULL_LITERAL = "null";

    /** Highest ICF spec version this parser implements. See spec §74. */
    public static final int SUPPORTED_MAJOR_VERSION = 1;
    public static final int SUPPORTED_MINOR_VERSION = 1;

    /** The default comment character (spec v1.1 §55). */
    public static final char COMMENT_CHAR = '#';

    /**
     * Shape of a candidate {@code Type:Id} reference (spec §44): an identifier
     * (per the v1.1 EBNF, letters/digits/{@code _ . -}), a colon, then
     * non-whitespace. The leading identifier requirement and the declared-type
     * gate in {@link Job#validateAfterParse()} keep emails ({@code a@b.com}),
     * URLs ({@code http://x}) and times ({@code 09:00:00}) from being treated
     * as references.
     */
    private static final Pattern REFERENCE_CANDIDATE = Pattern.compile("^[A-Za-z_][A-Za-z0-9_.\\-]*:\\S+$");

    /** Reserved directive names (spec §9); discouraged as object/collection names since 1.1. */
    private static final Set<String> RESERVED_DIRECTIVE_NAMES = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList("kind", "version", "encoding", "delimiter", "escape",
                    "namespace", "vendor", "generator", "created", "modified", "revision",
                    "hashmethod", "checksum", "index", "metadata", "schema", "masters",
                    "data", "record")));

    /** Standard schema annotation names (spec §26). */
    private static final Set<String> STANDARD_SCHEMA_ANNOTATIONS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(SchemaNode.ANNOTATION_INDEXES, SchemaNode.ANNOTATION_DEFAULTS,
                    SchemaNode.ANNOTATION_CONSTRAINTS, SchemaNode.ANNOTATION_EXPRESSIONS)));

    /** Standard row annotation names (spec §46). */
    private static final Set<String> STANDARD_ROW_ANNOTATIONS =
            Collections.singleton(IcfObject.ANNOTATION_OVERRIDES);

    public ParseResult parse(String text) {
        Job job = new Job(text);
        job.run();
        return new ParseResult(job.buildDocument(), job.messages);
    }

    private enum Section {
        HEADER, METADATA, SCHEMA, MASTERS, DATA
    }

    /** One frame on the schema-building indentation stack. */
    private static final class SchemaFrame {
        final int indent;
        final SchemaNode node;

        SchemaFrame(int indent, SchemaNode node) {
            this.indent = indent;
            this.node = node;
        }
    }

    /** One frame on the data-building indentation stack. */
    private static final class DataFrame {
        final int indent;
        final SchemaNode schemaNode; // null for the synthetic root
        final IcfNode container;     // IcfObject (object/container/root) or IcfArray (collection)

        DataFrame(int indent, SchemaNode schemaNode, IcfNode container) {
            this.indent = indent;
            this.schemaNode = schemaNode;
            this.container = container;
        }
    }

    /**
     * One frame on the masters-building indentation stack. A frame is either a
     * <b>container</b> (a grouping header such as {@code masters:} or a nested-master
     * parent like {@code masterindextables:} &mdash; {@code typeName}/{@code array}
     * are {@code null}) or a <b>leaf type</b> that receives master rows
     * ({@code typeName}/{@code array} are set).
     */
    private static final class MasterFrame {
        final int indent;
        final SchemaNode schemaNode; // resolved schema for this declaration; may be null
        final String typeName;       // master type name when this frame receives rows; null for containers
        final IcfArray array;        // rows array when this is a leaf type; null for containers

        MasterFrame(int indent, SchemaNode schemaNode, String typeName, IcfArray array) {
            this.indent = indent;
            this.schemaNode = schemaNode;
            this.typeName = typeName;
            this.array = array;
        }
    }

    /** A {@code Type:Id} value seen in a row, pending referential-integrity check. */
    private static final class MasterRef {
        final int line;
        final String value;
        final IcfObject recordData;   // enclosing record's body when seen in @data; null in @masters
        final List<String> primary;   // enclosing record's primary names; null in @masters

        MasterRef(int line, String value, IcfObject recordData, List<String> primary) {
            this.line = line;
            this.value = value;
            this.recordData = recordData;
            this.primary = primary;
        }
    }

    /** A schema node declared with a reserved directive name, pending the §9 check. */
    private static final class ReservedNameUse {
        final String name;
        final int line;

        ReservedNameUse(String name, int line) {
            this.name = name;
            this.line = line;
        }
    }

    /** One parsed row bound to its schema node, for post-parse constraint validation (spec §65). */
    private static final class RowBinding {
        final SchemaNode node;
        final IcfObject row;
        final int line;

        RowBinding(SchemaNode node, IcfObject row, int line) {
            this.node = node;
            this.row = row;
            this.line = line;
        }
    }

    /**
     * The currently open annotation ({@code !name:}): either a schema annotation
     * owned by a {@link SchemaNode} or a row annotation owned by a row's
     * {@link IcfObject}. Subsequent {@code =} rows add entries to it.
     *
     * <p>A <b>sink</b> target is kept open after a failed opener
     * ({@code ANNOTATION_WITHOUT_OWNER} / {@code ROW_ANNOTATION_WITHOUT_ROW}) so
     * the annotation's entry rows are consumed and discarded instead of
     * cascading into secondary diagnostics — one diagnostic per root cause,
     * uniform across icfj/icfpy/icf.js.
     */
    private static final class AnnotationTarget {
        final SchemaNode schemaOwner; // set for schema annotations
        final IcfObject rowOwner;     // set for row annotations
        final String name;
        final boolean discard;        // sink: entries are swallowed, not stored or checked

        private AnnotationTarget(SchemaNode schemaOwner, IcfObject rowOwner, String name, boolean discard) {
            this.schemaOwner = schemaOwner;
            this.rowOwner = rowOwner;
            this.name = name;
            this.discard = discard;
        }

        static AnnotationTarget forSchema(SchemaNode owner, String name) {
            return new AnnotationTarget(owner, null, name, false);
        }

        static AnnotationTarget forRow(IcfObject owner, String name) {
            return new AnnotationTarget(null, owner, name, false);
        }

        /** A discarded schema-annotation sink (throwaway node keeps schemaOwner non-null). */
        static AnnotationTarget schemaSink(String name) {
            return new AnnotationTarget(new SchemaNode("", false), null, name, true);
        }

        /** A discarded row-annotation sink (throwaway row keeps rowOwner non-null). */
        static AnnotationTarget rowSink(String name) {
            return new AnnotationTarget(null, new IcfObject(), name, true);
        }

        void addEntry(String entry) {
            if (schemaOwner != null) {
                schemaOwner.addAnnotationEntry(name, entry);
            } else {
                rowOwner.addRowAnnotationEntry(name, entry);
            }
        }
    }

    /**
     * A row whose content ends with a trailing unescaped delimiter (spec §59):
     * subsequent bare-value lines are appended until the final segment arrives,
     * then the joined text is dispatched to the owning section's handler.
     */
    private static final class PendingRow {
        final Section section;
        final int indent;
        final int lineNo;
        final StringBuilder text;

        PendingRow(Section section, int indent, int lineNo, String firstSegment) {
            this.section = section;
            this.indent = indent;
            this.lineNo = lineNo;
            this.text = new StringBuilder(firstSegment);
        }
    }

    /** Mutable state for a single parse. */
    private static final class Job {

        final String text;
        final List<ValidationMessage> messages = new ArrayList<>();
        final IcfMetadata metadata = new IcfMetadata();
        final IcfSchemas schemas = new IcfSchemas();
        final IcfMasters masters = new IcfMasters();
        final List<IcfRecord> records = new ArrayList<>();
        // `Type:Id` values seen in any row (masters + data), resolved against the
        // fully-built masters in validateAfterParse (masters always parse before data).
        final List<MasterRef> refChecks = new ArrayList<>();
        // Schema nodes declared with reserved directive names (spec §9); warned
        // in validateAfterParse (applies to every document kind since ICX 1.1).
        final List<ReservedNameUse> reservedNameUses = new ArrayList<>();
        // Every parsed row bound to its schema node, for constraint validation (spec §65).
        final List<RowBinding> rowBindings = new ArrayList<>();

        char delimiter = IcfMetadata.DEFAULT_DELIMITER;
        char escape = IcfMetadata.DEFAULT_ESCAPE;
        boolean sawSchema;
        boolean sawData;
        boolean sawMasters;

        Section section = Section.HEADER;
        final Deque<SchemaFrame> schemaStack = new ArrayDeque<>();
        // The IcfSchema being populated while in SCHEMA section.
        IcfSchema currentSchema;
        String currentSchemaId;

        // Current record being filled.
        Map<String, String> currentRecordAttrs;
        IcfObject currentRecordData;
        // The schema chosen for the current record (by its `schema=` attribute, else the default).
        IcfSchema currentRecordSchema;
        // The record's parsed `primary=` names (spec §39) and its @record line.
        List<String> currentRecordPrimary = Collections.emptyList();
        int currentRecordLine;
        final Deque<DataFrame> dataStack = new ArrayDeque<>();

        // Masters-building indentation stack (supports nested master containers).
        final Deque<MasterFrame> masterStack = new ArrayDeque<>();

        // v1.1 annotation state: the currently open `!name:` (spec §25/§46) that
        // subsequent `=` rows feed entries into, plus the most recent row objects
        // that a data/masters row annotation would bind to.
        AnnotationTarget openAnnotation;
        IcfObject lastDataRow;
        IcfObject lastMasterRow;

        // v1.1 multiline value row (spec §59) being accumulated, or null.
        PendingRow pendingRow;

        // The @version directive value/line, checked at the end of the parse so
        // the @kind icx exemption (ICX 1.2 §14) applies regardless of order.
        String pendingVersionValue;
        int pendingVersionLine;

        // Preformatted text block (spec §18) reading state.
        boolean inTextBlock;
        String textBlockTag;
        int textBlockIndent;
        int textBlockOpenLine;
        StringBuilder textBlockBuffer;
        DataFrame textBlockOwner;

        Job(String text) {
            // Spec §24: ignore a UTF-8 BOM (U+FEFF) if present at the very start of the document.
            if (text == null) {
                this.text = "";
            } else if (!text.isEmpty() && text.charAt(0) == '﻿') {
                this.text = text.substring(1);
            } else {
                this.text = text;
            }
        }

        void run() {
            // Schema stack is pushed lazily, when the first @schema directive enters SCHEMA state.

            String[] lines = this.text.split("\r\n|\r|\n", -1);
            for (int idx = 0; idx < lines.length; idx++) {
                int lineNo = idx + 1;
                String raw = lines[idx];

                // Text-block mode: capture every line verbatim until the matching closing tag.
                // Even @directives and # are ordinary text inside a block (spec §18).
                if (inTextBlock) {
                    handleTextBlockLine(raw, lineNo);
                    continue;
                }

                String content = raw.trim();
                if (content.isEmpty()) {
                    continue; // blank lines are ignored (a pending multiline row persists, spec §59)
                }

                // Comment lines (spec v1.1 §55): a line whose first non-blank character is
                // the comment character is ignored everywhere outside text blocks, exactly
                // like a blank line (pending rows persist; semantics never affected).
                if (content.charAt(0) == COMMENT_CHAR) {
                    continue;
                }

                int indent = leadingIndent(raw, lineNo);

                // Multiline value rows (spec §59): while a row is pending, a line is a
                // continuation segment only when BOTH hold — it is indented strictly
                // deeper than the line that started the row ("aligned beneath the
                // first value"), and it is not structural (a directive, new row,
                // annotation, field list, declaration, or text block). Any other line
                // closes the pending row first and is then processed normally.
                if (pendingRow != null) {
                    if (indent <= pendingRow.indent || terminatesPendingRow(content)) {
                        finalizePendingRow();
                        // fall through: the current line is handled below.
                    } else {
                        pendingRow.text.append(content);
                        if (!endsWithTrailingDelimiter(content)) {
                            finalizePendingRow(); // this was the final segment
                        }
                        continue;
                    }
                }

                if (content.charAt(0) == '@') {
                    handleDirective(content, lineNo);
                } else if (startsPendingRow(content)) {
                    pendingRow = new PendingRow(section, indent, lineNo, content);
                } else if (section == Section.METADATA) {
                    handleMetadataLine(content, lineNo);
                } else if (section == Section.SCHEMA) {
                    handleSchemaLine(content, indent, lineNo);
                } else if (section == Section.MASTERS) {
                    handleMastersLine(content, indent, lineNo);
                } else if (section == Section.DATA) {
                    ensureRecord(lineNo);
                    handleDataLine(content, indent, lineNo);
                } else {
                    error("STRAY_LINE", "Content found before the @schema section.", lineNo);
                }
            }
            if (pendingRow != null) {
                finalizePendingRow(); // end of input closes the row with what it has
            }
            if (inTextBlock) {
                error("UNCLOSED_TEXT_BLOCK",
                        "Text block '<<" + textBlockTag + "' (opened at line "
                                + textBlockOpenLine + ") was never closed with '" + textBlockTag + ">>'.",
                        textBlockOpenLine);
                // Flush whatever was collected so the value is still captured.
                finalizeTextBlock(textBlockOpenLine);
            }
            finishRecord();
            validateAfterParse();
        }

        // ---- multiline value rows (spec §59, since ICF 1.1) ---------------

        /**
         * True when {@code content} begins a row that may continue on following
         * lines: a {@code =}/{@code -} row (or, in {@code @data}, a compact
         * object line) whose content ends with a trailing unescaped delimiter.
         * Annotation entry rows are {@code =} rows and are covered the same way.
         */
        private boolean startsPendingRow(String content) {
            if (!endsWithTrailingDelimiter(content)) {
                return false;
            }
            char first = content.charAt(0);
            switch (section) {
                case SCHEMA:
                    return first == '='; // annotation entry rows
                case MASTERS:
                    return first == '=' || first == '-';
                case DATA:
                    return first == '=' || first == '-' || findCompactColon(content) > 0;
                default:
                    return false;
            }
        }

        /**
         * The structural half of the combined continuation rule: {@code content}
         * closes a pending multiline row without being consumed when it is a
         * directive (closes unconditionally per the uniform 1.1 behavior
         * contract), a new row, an annotation, a field list, a declaration, or a
         * text block. The other half — the indent gate in the line loop — requires
         * continuation segments to be indented strictly deeper than the row-start
         * line (spec §59: continuation lines align beneath the first value).
         * Together they ensure every valid v1.0 document keeps its exact meaning:
         * only deeper-indented bare-value lines (formerly {@code UNEXPECTED_*_LINE}
         * errors) are continuation segments.
         */
        private boolean terminatesPendingRow(String content) {
            char first = content.charAt(0);
            if (first == '@' || first == '=' || first == '-' || first == '!' || first == '[') {
                return true;
            }
            if (parseOpeningTag(content) != null) {
                return true;
            }
            return endsWithUnescapedColon(content);
        }

        /** Dispatches the accumulated row text to the section it was started in. */
        private void finalizePendingRow() {
            PendingRow row = pendingRow;
            pendingRow = null;
            String content = row.text.toString();
            if (row.section == Section.SCHEMA) {
                handleSchemaLine(content, row.indent, row.lineNo);
            } else if (row.section == Section.MASTERS) {
                handleMastersLine(content, row.indent, row.lineNo);
            } else if (row.section == Section.DATA) {
                ensureRecord(row.lineNo);
                handleDataLine(content, row.indent, row.lineNo);
            }
        }

        /** True when {@code s} ends with the delimiter and that delimiter is not escaped. */
        private boolean endsWithTrailingDelimiter(String s) {
            int len = s.length();
            if (len == 0 || s.charAt(len - 1) != delimiter) {
                return false;
            }
            int escapes = 0;
            int i = len - 2;
            while (i >= 0 && s.charAt(i) == escape) {
                escapes++;
                i--;
            }
            return escapes % 2 == 0;
        }

        // ---- directives -------------------------------------------------

        private void handleDirective(String content, int lineNo) {
            openAnnotation = null; // any directive closes an open annotation
            String body = content.substring(1);
            int sp = indexOfWhitespace(body);
            String name = sp < 0 ? body : body.substring(0, sp);
            String value = sp < 0 ? "" : body.substring(sp + 1).trim();

            switch (name) {
                case "metadata":
                    if (sawSchema) {
                        warn("METADATA_AFTER_SCHEMA",
                                "@metadata should appear before the first @schema definition.", lineNo);
                    }
                    section = Section.METADATA;
                    return;
                case "schema":
                    finishRecord();
                    resetMasterType();
                    section = Section.SCHEMA;
                    sawSchema = true;
                    startSchema(extractSchemaId(value, lineNo));
                    return;
                case "masters":
                    finishRecord();
                    resetMasterType();
                    if (!sawSchema) {
                        warn("MASTERS_BEFORE_SCHEMA",
                                "@masters appeared before @schema; master types cannot be validated.", lineNo);
                    }
                    section = Section.MASTERS;
                    sawMasters = true;
                    masterStack.push(new MasterFrame(-1, null, null, null));
                    return;
                case "data":
                    finishRecord();
                    resetMasterType();
                    section = Section.DATA;
                    sawData = true;
                    return;
                case "record":
                    if (section != Section.DATA) {
                        warn("RECORD_OUTSIDE_DATA",
                                "@record encountered outside the @data section; treating as data.", lineNo);
                        section = Section.DATA;
                        sawData = true;
                    }
                    startRecord(value, lineNo);
                    return;
                default:
                    metadata.put(name, value);
                    if ("delimiter".equals(name)) {
                        delimiter = IcfMetadata.resolveDelimiter(value);
                    } else if ("escape".equals(name)) {
                        escape = IcfMetadata.resolveEscape(value);
                    } else if ("version".equals(name)) {
                        // Deferred to validateAfterParse: the ICF version gate does
                        // not apply to @kind icx documents, whose @version is the
                        // ICX spec version (ICX 1.2 §14) — and @kind may appear on
                        // either side of @version.
                        pendingVersionValue = value;
                        pendingVersionLine = lineNo;
                    }
            }
        }

        /**
         * Spec §23 (Version Compatibility Guidance):
         * <ul>
         *   <li>higher major version &rarr; SHOULD reject (error).</li>
         *   <li>higher minor version &rarr; MAY continue while ignoring unsupported features (warn).</li>
         * </ul>
         */
        private void checkVersion(String version, int lineNo) {
            if (version == null || version.isEmpty()) {
                return;
            }
            int dot = version.indexOf('.');
            try {
                int major = Integer.parseInt(dot < 0 ? version : version.substring(0, dot));
                int minor = dot < 0 ? 0 : Integer.parseInt(version.substring(dot + 1));
                if (major > SUPPORTED_MAJOR_VERSION) {
                    error("UNSUPPORTED_MAJOR_VERSION",
                            "Document declares @version " + version
                                    + " but this parser supports up to "
                                    + SUPPORTED_MAJOR_VERSION + "."
                                    + SUPPORTED_MINOR_VERSION + ".", lineNo);
                } else if (major == SUPPORTED_MAJOR_VERSION && minor > SUPPORTED_MINOR_VERSION) {
                    warn("HIGHER_MINOR_VERSION",
                            "Document declares @version " + version
                                    + "; this parser supports up to "
                                    + SUPPORTED_MAJOR_VERSION + "."
                                    + SUPPORTED_MINOR_VERSION
                                    + " &mdash; unsupported features will be ignored.", lineNo);
                }
            } catch (NumberFormatException ignored) {
                // Non-numeric version; treat as informational and continue.
            }
        }

        // ---- metadata (@metadata user-defined section) -----------------

        private void handleMetadataLine(String content, int lineNo) {
            int colon = content.indexOf(':');
            if (colon < 0) {
                error("UNEXPECTED_METADATA_LINE",
                        "Metadata line must be 'key: value': " + content, lineNo);
                return;
            }
            String key = content.substring(0, colon).trim();
            String value = content.substring(colon + 1).trim();
            if (key.isEmpty()) {
                error("EMPTY_METADATA_KEY", "Metadata entry has an empty key.", lineNo);
                return;
            }
            metadata.putUserMetadata(key, value);
        }

        // ---- schema -----------------------------------------------------

        /** Begins a new schema with the given id (empty string for anonymous). */
        private void startSchema(String id) {
            if (id == null) {
                id = IcfSchemas.DEFAULT_ID;
            }
            if (schemas.has(id) && !id.isEmpty()) {
                warn("DUPLICATE_SCHEMA_ID",
                        "Duplicate schema id '" + id + "'; subsequent definitions extend the first.", 0);
            }
            currentSchema = schemas.getOrCreate(id);
            currentSchemaId = id;
            schemaStack.clear();
            schemaStack.push(new SchemaFrame(-1, currentSchema.getRoot()));
        }

        /** Reads the {@code id} attribute from a {@code @schema} directive's value text. */
        private String extractSchemaId(String value, int lineNo) {
            if (value == null || value.isEmpty()) {
                return IcfSchemas.DEFAULT_ID;
            }
            Map<String, String> attrs = parseRecordAttributes(value, lineNo);
            String id = attrs.get("id");
            return id == null ? IcfSchemas.DEFAULT_ID : id;
        }

        private void handleSchemaLine(String content, int indent, int lineNo) {
            if (currentSchema == null) {
                // Defensive: should not happen because we enter SCHEMA state only via startSchema.
                startSchema(IcfSchemas.DEFAULT_ID);
            }
            char first = content.charAt(0);
            if (first == '!') {
                handleSchemaAnnotationLine(content, indent, lineNo);
                return;
            }
            if (first == '=') {
                if (openAnnotation != null && openAnnotation.schemaOwner != null) {
                    addAnnotationEntries(openAnnotation, content.substring(1), lineNo);
                    return;
                }
                error("UNEXPECTED_SCHEMA_LINE",
                        "Schema line is neither a declaration nor a field list: " + content, lineNo);
                return;
            }
            openAnnotation = null; // a field list or declaration closes an open annotation
            if (first == '[') {
                List<String> fields = parseFieldList(content, lineNo);
                popSchemaTo(indent);
                SchemaNode owner = schemaStack.peek().node;
                if (owner == currentSchema.getRoot()) {
                    error("FIELD_LIST_WITHOUT_OWNER",
                            "Field list is not attached to any object or collection.", lineNo);
                    return;
                }
                if (!owner.getFields().isEmpty()) {
                    warn("DUPLICATE_FIELD_LIST",
                            "Object '" + owner.getName() + "' already has a field list; overwriting.", lineNo);
                }
                owner.setFields(fields);
                return;
            }

            if (!endsWithUnescapedColon(content)) {
                error("UNEXPECTED_SCHEMA_LINE",
                        "Schema line is neither a declaration nor a field list: " + content, lineNo);
                return;
            }

            String rawName = content.substring(0, content.length() - 1).trim();
            boolean collection = rawName.endsWith("[]");
            if (collection) {
                rawName = rawName.substring(0, rawName.length() - 2);
            }
            String nodeName = IcfEscaper.unescape(rawName.trim(), escape);
            if (nodeName.isEmpty()) {
                error("EMPTY_NODE_NAME", "Declaration has an empty name.", lineNo);
                return;
            }

            popSchemaTo(indent);
            SchemaNode parent = schemaStack.peek().node;
            if (parent.hasChild(nodeName)) {
                warn("DUPLICATE_NODE",
                        "Duplicate declaration of '" + nodeName + "'; overwriting previous definition.", lineNo);
            }
            if (RESERVED_DIRECTIVE_NAMES.contains(nodeName)) {
                // Warned in validateAfterParse, keeping all reserved-name
                // diagnostics grouped in the final pass.
                reservedNameUses.add(new ReservedNameUse(nodeName, lineNo));
            }
            SchemaNode node = new SchemaNode(nodeName, collection);
            parent.addChild(node);
            schemaStack.push(new SchemaFrame(indent, node));
        }

        private void popSchemaTo(int indent) {
            while (schemaStack.size() > 1 && schemaStack.peek().indent >= indent) {
                schemaStack.pop();
            }
        }

        // ---- annotations (spec §25–§32, §46–§47, since ICF 1.1) -----------

        /**
         * Handles a {@code !name:} line inside {@code @schema}. The annotation is
         * owned by the immediately enclosing object; entries follow on {@code =}
         * rows, or inline after the colon (compact form).
         */
        private void handleSchemaAnnotationLine(String content, int indent, int lineNo) {
            openAnnotation = null;
            int colon = findUnescapedColon(content);
            String name = colon > 1 ? IcfEscaper.unescape(content.substring(1, colon).trim(), escape) : "";
            if (colon < 0 || name.isEmpty()) {
                error("UNEXPECTED_SCHEMA_LINE", "Annotation line is malformed: " + content, lineNo);
                return;
            }
            popSchemaTo(indent);
            SchemaNode owner = schemaStack.peek().node;
            if (owner == currentSchema.getRoot()) {
                error("ANNOTATION_WITHOUT_OWNER",
                        "Annotation \"!" + name + "\" has no enclosing object or collection.", lineNo);
                // Keep a discarded sink open so the annotation's entry rows are
                // swallowed instead of cascading into UNEXPECTED_SCHEMA_LINE errors.
                openAnnotation = AnnotationTarget.schemaSink(name);
                return;
            }
            if (!owner.getChildren().isEmpty()) {
                warn("ANNOTATION_AFTER_CHILDREN",
                        "Annotation \"!" + name + "\" on \"" + owner.getName()
                                + "\" appears after child objects; annotations should precede children (spec §22).",
                        lineNo);
            }
            checkAnnotationName(name, STANDARD_SCHEMA_ANNOTATIONS, lineNo);
            owner.declareAnnotation(name);
            openAnnotation = AnnotationTarget.forSchema(owner, name);
            String rest = content.substring(colon + 1).trim();
            if (!rest.isEmpty()) {
                addAnnotationEntries(openAnnotation, rest, lineNo);
            }
        }

        /**
         * Handles a {@code !name:} line inside {@code @data} or {@code @masters}:
         * the annotation binds to the immediately preceding row (spec §46).
         */
        private void handleRowAnnotationLine(String content, int lineNo, IcfObject lastRow, boolean inData) {
            openAnnotation = null;
            int colon = findUnescapedColon(content);
            String name = colon > 1 ? IcfEscaper.unescape(content.substring(1, colon).trim(), escape) : "";
            if (colon < 0 || name.isEmpty()) {
                error(inData ? "UNEXPECTED_DATA_LINE" : "UNEXPECTED_MASTERS_LINE",
                        "Annotation line is malformed: " + content, lineNo);
                return;
            }
            if (lastRow == null) {
                error("ROW_ANNOTATION_WITHOUT_ROW",
                        "Annotation \"!" + name + "\" has no preceding row to attach to.", lineNo);
                // Keep a discarded sink open so the annotation's entry rows are
                // swallowed instead of cascading into ROW_WITHOUT_OWNER errors.
                openAnnotation = AnnotationTarget.rowSink(name);
                return;
            }
            checkAnnotationName(name, STANDARD_ROW_ANNOTATIONS, lineNo);
            lastRow.declareRowAnnotation(name);
            openAnnotation = AnnotationTarget.forRow(lastRow, name);
            String rest = content.substring(colon + 1).trim();
            if (!rest.isEmpty()) {
                addAnnotationEntries(openAnnotation, rest, lineNo);
            }
        }

        /**
         * Splits entry text on the delimiter, unescapes, checks well-formedness,
         * and stores. Entries of a discarded sink (failed opener) are swallowed
         * without checks or storage.
         */
        private void addAnnotationEntries(AnnotationTarget target, String entriesText, int lineNo) {
            if (target.discard) {
                return;
            }
            for (String entry : IcfEscaper.splitAndUnescape(entriesText, delimiter, escape)) {
                if (entry.isEmpty()) {
                    continue;
                }
                checkAnnotationEntry(target.name, entry, lineNo);
                target.addEntry(entry);
            }
        }

        /**
         * Warns ({@code UNKNOWN_ANNOTATION}) for a non-namespaced, non-standard
         * annotation name. Namespaced names (containing a dot) are always accepted.
         */
        private void checkAnnotationName(String name, Set<String> standardNames, int lineNo) {
            if (standardNames.contains(name) || name.indexOf('.') >= 0) {
                return;
            }
            warn("UNKNOWN_ANNOTATION",
                    "Annotation \"!" + name + "\" is not a standard or namespaced annotation name;"
                            + " it is preserved but not interpreted.", lineNo);
        }

        /**
         * Warns ({@code MALFORMED_ANNOTATION_ENTRY}) when a standard annotation's
         * entry is missing the separator its form requires. The raw entry is still
         * preserved.
         */
        private void checkAnnotationEntry(String name, String entry, int lineNo) {
            switch (name) {
                case SchemaNode.ANNOTATION_DEFAULTS:
                case SchemaNode.ANNOTATION_EXPRESSIONS:
                case IcfObject.ANNOTATION_OVERRIDES:
                    if (entry.indexOf('=') <= 0) {
                        warn("MALFORMED_ANNOTATION_ENTRY",
                                "Entry \"" + entry + "\" of annotation \"!" + name
                                        + "\" is missing its '=' assignment.", lineNo);
                    }
                    return;
                case SchemaNode.ANNOTATION_CONSTRAINTS: {
                    int colon = entry.indexOf(':');
                    if (colon <= 0 || colon == entry.length() - 1) {
                        warn("MALFORMED_ANNOTATION_ENTRY",
                                "Entry \"" + entry + "\" of annotation \"!" + name
                                        + "\" is missing its ':' keyword.", lineNo);
                    }
                    return;
                }
                default:
                    // !indexes and non-standard annotations accept any entry text.
            }
        }

        /** Index of the first unescaped colon in {@code content}, or {@code -1}. */
        private int findUnescapedColon(String content) {
            for (int i = 0; i < content.length(); i++) {
                char c = content.charAt(i);
                if (c == escape && i + 1 < content.length()) {
                    i++;
                    continue;
                }
                if (c == ':') {
                    return i;
                }
            }
            return -1;
        }

        // ---- data -------------------------------------------------------

        private void handleDataLine(String content, int indent, int lineNo) {
            char firstChar = content.charAt(0);
            // Spec §46: a `!name:` line binds a row annotation to the preceding row.
            if (firstChar == '!') {
                handleRowAnnotationLine(content, lineNo, lastDataRow, true);
                return;
            }
            // While a row annotation is open, `=` rows are its entries.
            if (firstChar == '=' && openAnnotation != null && openAnnotation.rowOwner != null) {
                addAnnotationEntries(openAnnotation, content.substring(1), lineNo);
                return;
            }
            openAnnotation = null; // any other data line closes an open annotation

            // Spec §12: compact object syntax — `Name:val1, val2` is equivalent to
            // `Name:` + `= val1, val2`. The name has no whitespace before the colon and
            // the line continues with values after it.
            int compactColon = findCompactColon(content);
            if (compactColon > 0) {
                String rawName = content.substring(0, compactColon);
                String valuesPart = content.substring(compactColon + 1);
                handleCompactObject(rawName, valuesPart, indent, lineNo);
                return;
            }

            String openingTag = parseOpeningTag(content);
            if (openingTag != null) {
                popDataTo(indent);
                DataFrame owner = dataStack.peek();
                if (owner.schemaNode == null) {
                    error("TEXT_BLOCK_WITHOUT_OWNER",
                            "Text block '<<" + openingTag + "' has no enclosing object or collection.", lineNo);
                    return;
                }
                if (!owner.schemaNode.isLeaf()) {
                    error("ROW_ON_CONTAINER",
                            "'" + owner.schemaNode.getName()
                                    + "' has child objects and cannot hold a text block.", lineNo);
                    return;
                }
                enterTextBlock(openingTag, indent, owner, lineNo);
                return;
            }
            char first = content.charAt(0);
            if (first == '=' || first == '-') {
                // Spec §9/§12: '=' is the single-row-object marker, '-' is the collection-item
                // marker. Both produce the same in-memory value; the parser accepts either and the
                // writer chooses based on the schema node's collection flag.
                List<String> values = IcfEscaper.splitAndUnescape(content.substring(1), delimiter, escape);
                popDataTo(indent);
                DataFrame owner = dataStack.peek();
                if (owner.schemaNode == null) {
                    error("ROW_WITHOUT_OWNER", "Data row has no enclosing object or collection.", lineNo);
                    return;
                }
                if (!owner.schemaNode.isLeaf()) {
                    error("ROW_ON_CONTAINER",
                            "'" + owner.schemaNode.getName() + "' has child objects and cannot hold a data row.",
                            lineNo);
                    return;
                }
                applyRow(owner, values, lineNo, first);
                return;
            }

            if (!endsWithUnescapedColon(content)) {
                error("UNEXPECTED_DATA_LINE",
                        "Data line is neither a node reference nor a row: " + content, lineNo);
                return;
            }

            String rawName = content.substring(0, content.length() - 1).trim();
            if (rawName.endsWith("[]")) {
                rawName = rawName.substring(0, rawName.length() - 2);
            }
            String name = IcfEscaper.unescape(rawName.trim(), escape);

            popDataTo(indent);
            DataFrame parentFrame = dataStack.peek();
            if (!(parentFrame.container instanceof IcfObject)) {
                error("CHILD_IN_COLLECTION",
                        "Named node '" + name + "' cannot be placed inside a collection.", lineNo);
                return;
            }
            IcfObject parentObject = (IcfObject) parentFrame.container;

            SchemaNode parentSchema = parentFrame.schemaNode == null
                    ? recordSchemaRoot()
                    : parentFrame.schemaNode;
            SchemaNode childSchema = parentSchema.getChild(name);
            if (childSchema == null) {
                // ICX spec §5: the shared `index[]:` schema applies to every type in
                // @masters/@data when no per-type entry is declared.
                childSchema = findSharedIndexSchema(name);
                if (childSchema == null) {
                    error("UNKNOWN_NODE",
                            "'" + name + "' is not declared in the schema under '"
                                    + describe(parentSchema) + "'.", lineNo);
                    childSchema = new SchemaNode(name, false); // ephemeral, keeps data
                }
            }

            if (childSchema.isCollection()) {
                IcfArray array = IcfNode.array();
                parentObject.set(name, array);
                dataStack.push(new DataFrame(indent, childSchema, array));
            } else {
                IcfObject object = IcfNode.object();
                parentObject.set(name, object);
                dataStack.push(new DataFrame(indent, childSchema, object));
            }
        }

        /**
         * Returns the index of the colon that separates the name from values in compact
         * object syntax (spec §12), or {@code -1} when the line is not a compact object.
         *
         * <p>Compact form: {@code Name:val1, val2, ...}. The name must contain no
         * whitespace, the colon must be unescaped and followed by at least one character,
         * and the line must not start with a reserved structural character.
         */
        private int findCompactColon(String content) {
            char first = content.charAt(0);
            if (first == '=' || first == '-' || first == '[' || first == '@' || first == '<') {
                return -1;
            }
            // Empty-name leaves nothing for the name half — bail.
            for (int i = 0; i < content.length(); i++) {
                char c = content.charAt(i);
                if (c == escape && i + 1 < content.length()) {
                    i++; // skip the escaped char
                    continue;
                }
                if (c == ' ' || c == '\t') {
                    // Whitespace before the colon disqualifies the line per spec.
                    return -1;
                }
                if (c == ':') {
                    if (i == 0 || i == content.length() - 1) {
                        return -1; // empty name or no values
                    }
                    return i;
                }
            }
            return -1;
        }

        /**
         * Parses a compact object line by synthesizing a "Name:" frame and applying the
         * values as a single row, then popping the frame.
         */
        private void handleCompactObject(String rawName, String valuesPart, int indent, int lineNo) {
            String name = IcfEscaper.unescape(rawName, escape);
            if (name.isEmpty()) {
                error("EMPTY_NODE_NAME", "Compact object has an empty name.", lineNo);
                return;
            }

            popDataTo(indent);
            DataFrame parentFrame = dataStack.peek();
            if (!(parentFrame.container instanceof IcfObject)) {
                error("CHILD_IN_COLLECTION",
                        "Compact object '" + name + "' cannot be placed inside a collection.", lineNo);
                return;
            }
            IcfObject parentObject = (IcfObject) parentFrame.container;

            SchemaNode parentSchema = parentFrame.schemaNode == null
                    ? recordSchemaRoot()
                    : parentFrame.schemaNode;
            SchemaNode childSchema = parentSchema.getChild(name);
            if (childSchema == null) {
                error("UNKNOWN_NODE",
                        "'" + name + "' is not declared in the schema under '"
                                + describe(parentSchema) + "'.", lineNo);
                childSchema = new SchemaNode(name, false);
            }
            if (!childSchema.isLeaf()) {
                error("ROW_ON_CONTAINER",
                        "Compact object '" + name + "' refers to a container node.", lineNo);
                return;
            }

            List<String> values = IcfEscaper.splitAndUnescape(valuesPart, delimiter, escape);
            // Attach a fresh container under the parent and apply the row to it.
            if (childSchema.isCollection()) {
                // Spec §43: compact syntax SHALL NOT be used for collection objects;
                // still parsed as a single row for resilience.
                warn("COMPACT_COLLECTION_SYNTAX",
                        "Compact object syntax used on collection \"" + name
                                + "\"; compact form is reserved for singleton objects (spec §43).", lineNo);
                IcfArray array = IcfNode.array();
                parentObject.set(name, array);
                DataFrame frame = new DataFrame(indent, childSchema, array);
                applyRow(frame, values, lineNo, (char) 0);
            } else {
                IcfObject object = IcfNode.object();
                parentObject.set(name, object);
                DataFrame frame = new DataFrame(indent, childSchema, object);
                applyRow(frame, values, lineNo, (char) 0);
            }
        }

        /**
         * Applies one row to its owner. {@code marker} is the row marker character
         * ({@code '='} or {@code '-'}) for spec §41/§42 discipline checks, or
         * {@code 0} when the row comes from a compact object or a text block.
         */
        private void applyRow(DataFrame owner, List<String> values, int lineNo, char marker) {
            SchemaNode node = owner.schemaNode;
            checkRowMarker(node, marker, lineNo);
            if (node.isCollection()) {
                IcfArray array = (IcfArray) owner.container;
                IcfObject row = buildRowObject(node, values, lineNo);
                array.add(row);
                lastDataRow = row;
            } else {
                IcfObject object = (IcfObject) owner.container;
                if (object.size() > 0) {
                    error("MULTIPLE_ROWS_FOR_OBJECT",
                            "Object '" + node.getName() + "' has more than one data row.", lineNo);
                }
                fillRowObject(object, node, values, lineNo);
                lastDataRow = object;
            }
        }

        /**
         * Spec §41/§42 (normative since 1.1): {@code =} is the singleton row marker
         * and {@code -} the collection row marker. The wrong marker still parses
         * exactly as before but draws a {@code WRONG_ROW_MARKER} warning.
         */
        private void checkRowMarker(SchemaNode node, char marker, int lineNo) {
            if (node == null) {
                return;
            }
            if (marker == '-' && !node.isCollection()) {
                warn("WRONG_ROW_MARKER",
                        "Row marker '-' used under singleton object \"" + node.getName()
                                + "\"; '=' is expected (spec §41).", lineNo);
            } else if (marker == '=' && node.isCollection()) {
                warn("WRONG_ROW_MARKER",
                        "Row marker '=' used under collection \"" + node.getName()
                                + "\"; '-' is expected (spec §42).", lineNo);
            }
        }

        private IcfObject buildRowObject(SchemaNode node, List<String> values, int lineNo) {
            IcfObject object = IcfNode.object();
            fillRowObject(object, node, values, lineNo);
            return object;
        }

        private void fillRowObject(IcfObject object, SchemaNode node, List<String> values, int lineNo) {
            // Spec §44/§45: record any `Type:Id`-shaped value (in masters or data) so
            // the final pass can verify it resolves — first against the enclosing
            // record's primary objects, then against the fully-built masters (which
            // covers forward references within @masters).
            boolean inRecord = section == Section.DATA && currentRecordData != null;
            for (String value : values) {
                if (REFERENCE_CANDIDATE.matcher(value).matches()) {
                    refChecks.add(new MasterRef(lineNo, value,
                            inRecord ? currentRecordData : null,
                            inRecord ? currentRecordPrimary : null));
                }
            }
            // Bind the row to its schema node for constraint validation (spec §65).
            rowBindings.add(new RowBinding(node, object, lineNo));
            List<String> fields = node.getFields();
            if (fields.isEmpty()) {
                error("MISSING_SCHEMA_FIELDS",
                        "'" + node.getName() + "' has no declared fields; using positional keys.", lineNo);
                for (int i = 0; i < values.size(); i++) {
                    object.set("field" + (i + 1), valueNode(values.get(i)));
                }
                return;
            }
            if (values.size() != fields.size()) {
                error("FIELD_COUNT_MISMATCH",
                        "'" + node.getName() + "' expects " + fields.size() + " value(s) but found "
                                + values.size() + ".", lineNo);
            }
            int limit = Math.min(fields.size(), values.size());
            for (int i = 0; i < limit; i++) {
                object.set(fields.get(i), valueNode(values.get(i)));
            }
        }

        private IcfNode valueNode(String value) {
            return NULL_LITERAL.equals(value) ? IcfNode.nullNode() : IcfNode.text(value);
        }

        // ---- text blocks (spec §18) ------------------------------------

        /**
         * Begins reading a preformatted text block. From this point on, every line
         * is captured verbatim until a matching {@code TAG>>} at the same indent
         * closes it.
         */
        private void enterTextBlock(String tag, int indent, DataFrame owner, int lineNo) {
            inTextBlock = true;
            textBlockTag = tag;
            textBlockIndent = indent;
            textBlockOpenLine = lineNo;
            textBlockBuffer = new StringBuilder();
            textBlockOwner = owner;
        }

        /**
         * Handles a single raw source line while in text-block mode. Strips up to
         * the opening tag's indentation (so round-trip stays stable) and appends
         * each line joined by {@code \n}. Closes the block on the matching tag.
         */
        private void handleTextBlockLine(String raw, int lineNo) {
            int indent = countLeadingSpaces(raw);
            String trimmed = raw.trim();
            if (indent == textBlockIndent && (textBlockTag + ">>").equals(trimmed)) {
                finalizeTextBlock(lineNo);
                return;
            }
            if (textBlockBuffer.length() > 0) {
                textBlockBuffer.append('\n');
            }
            // Strip up to the opening tag's indentation prefix (YAML literal-block style).
            int strip = Math.min(textBlockIndent, indent);
            textBlockBuffer.append(raw, strip, raw.length());
        }

        /** Applies the collected text to the owning leaf as a single-value row. */
        private void finalizeTextBlock(int lineNo) {
            String text = textBlockBuffer.toString();
            DataFrame owner = textBlockOwner;
            inTextBlock = false;
            textBlockTag = null;
            textBlockBuffer = null;
            textBlockOwner = null;
            if (owner == null || owner.schemaNode == null) {
                return;
            }
            applyRow(owner, java.util.Collections.singletonList(text), lineNo, (char) 0);
        }

        private int countLeadingSpaces(String raw) {
            int n = 0;
            while (n < raw.length()) {
                char c = raw.charAt(n);
                if (c == ' ' || c == '\t') {
                    n++;
                } else {
                    break;
                }
            }
            return n;
        }

        private void popDataTo(int indent) {
            while (dataStack.size() > 1 && dataStack.peek().indent >= indent) {
                dataStack.pop();
            }
        }

        // ---- records ----------------------------------------------------

        private void startRecord(String attributeText, int lineNo) {
            finishRecord();
            currentRecordAttrs = parseRecordAttributes(attributeText, lineNo);
            currentRecordSchema = resolveRecordSchema(currentRecordAttrs, lineNo);
            currentRecordData = IcfNode.object();
            currentRecordPrimary = parsePrimaryNames(currentRecordAttrs.get("primary"));
            currentRecordLine = lineNo;
            lastDataRow = null;
            openAnnotation = null;
            dataStack.clear();
            dataStack.push(new DataFrame(-1, null, currentRecordData));
        }

        /** Comma-splits a {@code primary=} attribute value (spec §39). */
        private List<String> parsePrimaryNames(String primary) {
            if (primary == null || primary.trim().isEmpty()) {
                return Collections.emptyList();
            }
            List<String> names = new ArrayList<>();
            for (String part : primary.split(",")) {
                String name = part.trim();
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            return names;
        }

        /**
         * Picks the schema a record's data is parsed against: the {@code schema=}
         * attribute when present, otherwise the document's default schema.
         */
        private IcfSchema resolveRecordSchema(Map<String, String> attrs, int lineNo) {
            String schemaId = attrs.get("schema");
            if (schemaId != null && !schemaId.isEmpty()) {
                IcfSchema chosen = schemas.get(schemaId);
                if (chosen != null) {
                    return chosen;
                }
                error("UNKNOWN_SCHEMA_ID",
                        "Record references schema id '" + schemaId
                                + "' but no such @schema was declared.", lineNo);
            }
            IcfSchema def = schemas.getDefault();
            return def == null ? new IcfSchema() : def;
        }

        /** Returns the root SchemaNode of the current record's schema. */
        private SchemaNode recordSchemaRoot() {
            if (currentRecordSchema == null) {
                IcfSchema def = schemas.getDefault();
                currentRecordSchema = def == null ? new IcfSchema() : def;
            }
            return currentRecordSchema.getRoot();
        }

        private void ensureRecord(int lineNo) {
            if (currentRecordData == null) {
                warn("IMPLICIT_RECORD",
                        "Data found before any @record; starting an implicit record.", lineNo);
                startRecord("", lineNo);
            }
        }

        private void finishRecord() {
            if (currentRecordData != null) {
                // Spec §39/§48: every `primary=` name must exist in the record body.
                for (String name : currentRecordPrimary) {
                    if (findNamedNode(currentRecordData, name) == null) {
                        warn("PRIMARY_OBJECT_NOT_FOUND",
                                "Record attribute primary names object \"" + name
                                        + "\" but no such object exists in the record.", currentRecordLine);
                    }
                }
                records.add(new IcfRecord(currentRecordAttrs, currentRecordData));
                currentRecordAttrs = null;
                currentRecordData = null;
                currentRecordSchema = null;
                currentRecordPrimary = Collections.emptyList();
                currentRecordLine = 0;
                lastDataRow = null;
                openAnnotation = null;
                dataStack.clear();
            }
        }

        /** Depth-first search of a record body for a field named {@code name}. */
        private static IcfNode findNamedNode(IcfObject data, String name) {
            IcfNode direct = data.get(name);
            if (direct != null) {
                return direct;
            }
            for (IcfNode child : data.fields().values()) {
                if (child.isObject()) {
                    IcfNode found = findNamedNode((IcfObject) child, name);
                    if (found != null) {
                        return found;
                    }
                }
            }
            return null;
        }

        /**
         * Splits a {@code @record} attribute string into {@code key=value} pairs,
         * treating the escape character as a way to embed whitespace inside a
         * value (e.g. {@code note=South\ Zone} &rarr; {@code "South Zone"}).
         */
        private Map<String, String> parseRecordAttributes(String attributeText, int lineNo) {
            Map<String, String> attrs = new LinkedHashMap<>();
            if (attributeText == null || attributeText.isEmpty()) {
                return attrs;
            }
            for (String token : tokenizeAttributes(attributeText)) {
                int eq = token.indexOf('=');
                if (eq < 0) {
                    String key = IcfEscaper.unescape(token, escape).trim();
                    if (!key.isEmpty()) {
                        warn("ATTRIBUTE_WITHOUT_VALUE",
                                "Record attribute '" + key + "' has no '=value' part; stored as empty.", lineNo);
                        attrs.put(key, "");
                    }
                } else {
                    String key = IcfEscaper.unescape(token.substring(0, eq), escape).trim();
                    String value = IcfEscaper.unescape(token.substring(eq + 1), escape).trim();
                    if (!key.isEmpty()) {
                        attrs.put(key, value);
                    }
                }
            }
            return attrs;
        }

        private List<String> tokenizeAttributes(String text) {
            List<String> tokens = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            int i = 0;
            int n = text.length();
            while (i < n) {
                char c = text.charAt(i);
                if (c == escape && i + 1 < n) {
                    current.append(c).append(text.charAt(i + 1));
                    i += 2;
                } else if (c == ' ' || c == '\t') {
                    if (current.length() > 0) {
                        tokens.add(current.toString());
                        current.setLength(0);
                    }
                    i++;
                } else {
                    current.append(c);
                    i++;
                }
            }
            if (current.length() > 0) {
                tokens.add(current.toString());
            }
            return tokens;
        }

        // ---- masters ----------------------------------------------------

        private void resetMasterType() {
            masterStack.clear();
            lastMasterRow = null;
        }

        private void handleMastersLine(String content, int indent, int lineNo) {
            char first = content.charAt(0);
            // Spec §46: a `!name:` line binds a row annotation to the preceding master row.
            if (first == '!') {
                handleRowAnnotationLine(content, lineNo, lastMasterRow, false);
                return;
            }
            // While a row annotation is open, `=` rows are its entries.
            if (first == '=' && openAnnotation != null && openAnnotation.rowOwner != null) {
                addAnnotationEntries(openAnnotation, content.substring(1), lineNo);
                return;
            }
            openAnnotation = null; // any other masters line closes an open annotation
            if (first == '=' || first == '-') {
                List<String> values = IcfEscaper.splitAndUnescape(content.substring(1), delimiter, escape);
                MasterFrame top = masterStack.peek();
                if (top == null || top.array == null) {
                    error("ROW_WITHOUT_MASTER_TYPE",
                            "Master row has no enclosing type declaration.", lineNo);
                    return;
                }
                checkRowMarker(top.schemaNode, first, lineNo);
                IcfObject row = IcfNode.object();
                fillRowObject(row, top.schemaNode, values, lineNo);
                top.array.add(row);
                lastMasterRow = row;
                return;
            }
            if (!endsWithUnescapedColon(content)) {
                error("UNEXPECTED_MASTERS_LINE",
                        "Master line is neither a type declaration nor a row: " + content, lineNo);
                return;
            }

            String rawName = content.substring(0, content.length() - 1).trim();
            if (rawName.endsWith("[]")) {
                rawName = rawName.substring(0, rawName.length() - 2);
            }
            String name = IcfEscaper.unescape(rawName.trim(), escape);
            if (name.isEmpty()) {
                error("EMPTY_NODE_NAME", "Master type declaration has an empty name.", lineNo);
                return;
            }

            popMastersTo(indent);
            MasterFrame parent = masterStack.peek();
            SchemaNode typeSchema = resolveMasterTypeSchema(parent, name);

            // A container declaration (e.g. the legacy `masters:` grouping or a
            // nested-master parent like `masterindextables:`) groups its leaf
            // children; it is not itself a master type. Push a frame so the
            // indentation stack can descend, but register no rows.
            if (typeSchema != null && !typeSchema.isLeaf()) {
                masterStack.push(new MasterFrame(indent, typeSchema, null, null));
                return;
            }

            if (typeSchema == null) {
                error("UNKNOWN_MASTER_TYPE",
                        "Master type '" + name + "' is not declared in any schema (neither under '"
                                + IcfMasters.MASTERS_NODE_NAME + "' nor as a top-level type).", lineNo);
                typeSchema = new SchemaNode(name, false);
            }

            IcfArray array = masters.putType(name);
            masterStack.push(new MasterFrame(indent, typeSchema, name, array));
        }

        private void popMastersTo(int indent) {
            while (masterStack.size() > 1 && masterStack.peek().indent >= indent) {
                masterStack.pop();
            }
        }

        /**
         * Resolves the schema for a master type declared inside the {@code @masters}
         * section. Prefers a child of the enclosing container frame (so a nested
         * declaration binds to the right node) before falling back to a
         * document-wide search.
         */
        private SchemaNode resolveMasterTypeSchema(MasterFrame parent, String name) {
            if (parent != null && parent.schemaNode != null) {
                SchemaNode child = parent.schemaNode.getChild(name);
                if (child != null) {
                    return child;
                }
            }
            return findMasterTypeSchema(name);
        }

        /**
         * Resolves a master-type schema by name. Searches every schema in the
         * document &mdash; first the legacy {@code masters:} container (spec §13),
         * then each schema's top-level nodes (the new style from spec §20 where
         * masters live in a dedicated {@code @schema id=Masters} block), then any
         * nested node declared as a child of a container anywhere in the schema
         * tree (so master types grouped under a parent such as
         * {@code masterindextables:} resolve), and finally falls back to a shared
         * {@code index} / {@code index[]} schema node (ICX spec §5 preferred format).
         */
        private SchemaNode findMasterTypeSchema(String typeName) {
            for (IcfSchema s : schemas.asMap().values()) {
                SchemaNode container = s.getTopLevelNode(IcfMasters.MASTERS_NODE_NAME);
                if (container != null) {
                    SchemaNode child = container.getChild(typeName);
                    if (child != null) {
                        return child;
                    }
                }
            }
            for (IcfSchema s : schemas.asMap().values()) {
                SchemaNode node = s.getTopLevelNode(typeName);
                if (node != null) {
                    return node;
                }
            }
            for (IcfSchema s : schemas.asMap().values()) {
                SchemaNode found = findDescendantNode(s.getRoot(), typeName);
                if (found != null) {
                    return found;
                }
            }
            return findSharedIndexSchema(typeName);
        }

        /** Depth-first search for a descendant schema node by name, in declaration order. */
        private static SchemaNode findDescendantNode(SchemaNode node, String name) {
            for (SchemaNode child : node.getChildren().values()) {
                if (child.getName().equals(name)) {
                    return child;
                }
                SchemaNode deeper = findDescendantNode(child, name);
                if (deeper != null) {
                    return deeper;
                }
            }
            return null;
        }

        /**
         * Returns a synthetic schema node using the shared index declaration's
         * fields (ICX 1.1 spec §6), or {@code null} when no shared schema is
         * declared. The ICX 1.1 name {@code recordindex} / {@code recordindex[]}
         * is resolved first; the legacy ICX 1.0 name {@code index} / {@code index[]}
         * is kept as a backward-compatible fallback.
         */
        private SchemaNode findSharedIndexSchema(String typeName) {
            SchemaNode shared = findSharedIndexNode("recordindex");
            if (shared == null) {
                shared = findSharedIndexNode("index"); // ICX 1.0 compat
            }
            if (shared == null) {
                return null;
            }
            SchemaNode synthetic = new SchemaNode(typeName, shared.isCollection());
            synthetic.setFields(new ArrayList<>(shared.getFields()));
            return synthetic;
        }

        /** First top-level node of the given name that declares fields, across all schemas. */
        private SchemaNode findSharedIndexNode(String name) {
            for (IcfSchema s : schemas.asMap().values()) {
                SchemaNode node = s.getTopLevelNode(name);
                if (node != null && !node.getFields().isEmpty()) {
                    return node;
                }
            }
            return null;
        }

        // ---- field list -------------------------------------------------

        private List<String> parseFieldList(String content, int lineNo) {
            int close = content.lastIndexOf(']');
            String inner;
            if (close < 0) {
                error("UNCLOSED_FIELD_LIST", "Field list is missing a closing ']'.", lineNo);
                inner = content.substring(1);
            } else {
                inner = content.substring(1, close);
            }
            List<String> fields = IcfEscaper.splitAndUnescape(inner, delimiter, escape);
            // A trailing delimiter or an empty bracket pair can yield blank names.
            if (fields.size() == 1 && fields.get(0).isEmpty()) {
                fields.clear();
            }
            return fields;
        }

        // ---- post-parse validation -------------------------------------

        private void validateAfterParse() {
            // ICX 1.2 §14: an ICX document's @version is the ICX spec version,
            // not the ICF language version — the ICF version gate is skipped
            // entirely for @kind icx documents.
            if (pendingVersionValue != null && !"icx".equals(metadata.getKind())) {
                checkVersion(pendingVersionValue, pendingVersionLine);
            }
            if (!sawSchema) {
                error("NO_SCHEMA", "Document has no @schema section.", 0);
            } else if (allSchemasEmpty()) {
                warn("EMPTY_SCHEMA", "The @schema section declares no objects.", 0);
            }
            if (!sawData) {
                warn("NO_DATA", "Document has no @data section.", 0);
            }
            checkReservedObjectNames();
            checkMasterReferences();
            validateConstraints();
        }

        /**
         * ICF spec §9 (since 1.1): schema object/collection names should not
         * reuse reserved directive names. Applies to every document kind — ICX
         * 1.1 §4 aligns ICX with this rule too, so legacy ICX 1.0 files using
         * the shared {@code index[]} structure draw this non-fatal warning
         * (the ICX 1.1 name is {@code recordindex[]}).
         */
        private void checkReservedObjectNames() {
            for (ReservedNameUse use : reservedNameUses) {
                warn("RESERVED_OBJECT_NAME",
                        "Schema object name \"" + use.name
                                + "\" is a reserved directive name and should not be used"
                                + " as an object or collection name (spec §9).", use.line);
            }
        }

        /**
         * Referential integrity (spec §44/§45): a {@code Type:Id} value is resolved
         * record-locally first (when {@code Type} is one of the enclosing record's
         * {@code primary=} names), then against the declared master types. Dangling
         * references draw {@code UNRESOLVED_PRIMARY_REFERENCE} /
         * {@code UNRESOLVED_MASTER_REFERENCE} warnings &mdash; never errors, so
         * values are never rejected. Runs last so forward references within
         * {@code @masters} resolve.
         */
        private void checkMasterReferences() {
            for (MasterRef ref : refChecks) {
                boolean joined = containsUnescapedPlus(ref.value);
                // Whole-first (checklist §12d.1): a master ID may itself contain
                // '+', so the complete value always gets the first try.
                if (resolvesWhole(ref, ref.value)) {
                    continue;
                }
                // ICX 1.2 §7: a Tags cell joins several typed references with '+'
                // and is "checked by ordinary referential-integrity validation".
                // When the whole value doesn't resolve (or isn't a declared-type
                // reference at all, e.g. `X:1+Vendor:V9`) and contains an
                // unescaped '+', validate each joined tag individually instead.
                if (joined) {
                    for (String part : splitPlusJoined(ref.value)) {
                        if (!REFERENCE_CANDIDATE.matcher(part).matches()) {
                            continue; // bare keyword tag — opaque to validation
                        }
                        String partCode = unresolvedReferenceCode(ref, part);
                        if (partCode != null) {
                            warnUnresolved(partCode, part, ref.line);
                        }
                    }
                    continue;
                }
                String code = unresolvedReferenceCode(ref, ref.value);
                if (code != null) {
                    warnUnresolved(code, ref.value, ref.line);
                }
            }
        }

        /**
         * True only when {@code value} is a declared-type (or primary-typed)
         * reference that actually resolves. "Not a reference at all" is
         * {@code false} here — the caller decides whether a '+'-joined fallback
         * applies.
         */
        private boolean resolvesWhole(MasterRef context, String value) {
            int colon = value.indexOf(':');
            if (colon <= 0) {
                return false;
            }
            String type = value.substring(0, colon);
            if (context.primary != null && context.primary.contains(type)
                    && IcfDocument.resolvePrimaryReference(context.recordData, context.primary, value) != null) {
                return true;
            }
            return masters.hasType(type) && masters.resolveReference(value) != null;
        }

        /**
         * Applies the spec §45 resolution order to one {@code Type:Id} value in
         * its record context. Returns {@code null} when the value resolves (or is
         * not a reference: its type is neither a primary name nor a declared
         * master type), else the diagnostic code the failure warrants.
         */
        private String unresolvedReferenceCode(MasterRef context, String value) {
            int colon = value.indexOf(':');
            if (colon <= 0) {
                return null;
            }
            String type = value.substring(0, colon);
            boolean primaryTyped = context.primary != null && context.primary.contains(type);
            if (primaryTyped) {
                if (IcfDocument.resolvePrimaryReference(context.recordData, context.primary, value) != null) {
                    return null; // primary resolution succeeds (and suppresses the master check)
                }
                if (masters.hasType(type) && masters.resolveReference(value) != null) {
                    return null; // resolved through the spec §45 fallback to global masters
                }
                return "UNRESOLVED_PRIMARY_REFERENCE";
            }
            if (!masters.hasType(type)) {
                return null; // prefix is not a declared master type — not a reference
            }
            return masters.resolveReference(value) == null ? "UNRESOLVED_MASTER_REFERENCE" : null;
        }

        private void warnUnresolved(String code, String value, int line) {
            String type = value.substring(0, value.indexOf(':'));
            if ("UNRESOLVED_PRIMARY_REFERENCE".equals(code)) {
                warn(code, "Reference \"" + value + "\" does not resolve to any \""
                        + type + "\" primary object in its record", line);
            } else {
                warn(code, "Reference \"" + value + "\" does not resolve to any \""
                        + type + "\" master record", line);
            }
        }

        /** True when {@code s} contains a {@code +} not preceded by the escape character. */
        private boolean containsUnescapedPlus(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == escape && i + 1 < s.length()) {
                    i++;
                    continue;
                }
                if (c == '+') {
                    return true;
                }
            }
            return false;
        }

        /** Splits a {@code +}-joined tag list, resolving tag-level escapes (ICX 1.2 §7). */
        private List<String> splitPlusJoined(String s) {
            List<String> parts = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == escape && i + 1 < s.length()) {
                    current.append(s.charAt(i + 1));
                    i++;
                    continue;
                }
                if (c == '+') {
                    parts.add(current.toString());
                    current.setLength(0);
                    continue;
                }
                current.append(c);
            }
            parts.add(current.toString());
            return parts;
        }

        // ---- constraint validation (spec §29/§65, since ICF 1.1) ----------

        /**
         * Validates {@code !constraints} annotations over every row bound to each
         * schema node across the whole document (masters rows of the matching type
         * plus every record's rows for that object). Constraints never make a
         * document invalid &mdash; violations are warnings only.
         */
        private void validateConstraints() {
            Map<SchemaNode, List<RowBinding>> rowsByNode = new LinkedHashMap<>();
            for (RowBinding binding : rowBindings) {
                rowsByNode.computeIfAbsent(binding.node, k -> new ArrayList<>()).add(binding);
            }
            Set<String> unknownKeywordsReported = new HashSet<>();
            for (IcfSchema schema : schemas.asMap().values()) {
                validateConstraintsUnder(schema.getRoot(), rowsByNode, unknownKeywordsReported);
            }
        }

        private void validateConstraintsUnder(SchemaNode node, Map<SchemaNode, List<RowBinding>> rowsByNode,
                                              Set<String> unknownKeywordsReported) {
            if (!node.getAnnotation(SchemaNode.ANNOTATION_CONSTRAINTS).isEmpty()) {
                validateNodeConstraints(node, rowsByNode.get(node), unknownKeywordsReported);
            }
            for (SchemaNode child : node.getChildren().values()) {
                validateConstraintsUnder(child, rowsByNode, unknownKeywordsReported);
            }
        }

        private void validateNodeConstraints(SchemaNode node, List<RowBinding> rows,
                                             Set<String> unknownKeywordsReported) {
            List<RowBinding> scope = rows == null ? Collections.emptyList() : rows;
            for (String entry : node.getAnnotation(SchemaNode.ANNOTATION_CONSTRAINTS)) {
                int colon = entry.indexOf(':');
                if (colon <= 0 || colon == entry.length() - 1) {
                    continue; // malformed entry — already warned at parse time
                }
                String field = entry.substring(0, colon).trim();
                String keyword = entry.substring(colon + 1).trim();
                if ("required".equals(keyword)) {
                    checkRequired(node, field, scope);
                } else if ("unique".equals(keyword)) {
                    checkUnique(node, field, scope);
                } else if (unknownKeywordsReported.add(keyword)) { // once per keyword
                    warn("UNKNOWN_CONSTRAINT",
                            "Constraint keyword \"" + keyword + "\" on field \"" + field + "\" of \""
                                    + node.getName() + "\" is not standardized; only \"required\" and"
                                    + " \"unique\" are validated.", 0);
                }
            }
        }

        /** Spec §29: {@code required} — the field must be present and non-empty in every row. */
        private void checkRequired(SchemaNode node, String field, List<RowBinding> rows) {
            for (RowBinding binding : rows) {
                if (isAbsentOrEmpty(binding.row.get(field))) {
                    warn("REQUIRED_FIELD_MISSING",
                            "Required field \"" + field + "\" of \"" + node.getName()
                                    + "\" is missing or empty.", binding.line);
                }
            }
        }

        /** Spec §29: {@code unique} — no two rows may repeat a value (absent/empty skipped). */
        private void checkUnique(SchemaNode node, String field, List<RowBinding> rows) {
            Set<String> seen = new HashSet<>();
            for (RowBinding binding : rows) {
                IcfNode value = binding.row.get(field);
                if (value == null || !value.isString() || value.textValue().isEmpty()) {
                    continue; // absent, empty and null values are skipped
                }
                if (!seen.add(value.textValue())) {
                    warn("UNIQUE_CONSTRAINT_VIOLATION",
                            "Duplicate value \"" + value.textValue() + "\" violates the unique"
                                    + " constraint on field \"" + field + "\" of \""
                                    + node.getName() + "\".", binding.line);
                }
            }
        }

        /** Missing entirely, or present as the empty string. A {@code null} literal is present. */
        private static boolean isAbsentOrEmpty(IcfNode value) {
            if (value == null || value.isMissing()) {
                return true;
            }
            return value.isString() && value.textValue().isEmpty();
        }

        private boolean allSchemasEmpty() {
            if (schemas.isEmpty()) {
                return true;
            }
            for (IcfSchema s : schemas.asMap().values()) {
                if (!s.isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        IcfDocument buildDocument() {
            return new IcfDocument(metadata, schemas, masters, records);
        }

        // ---- helpers ----------------------------------------------------

        private void error(String code, String message, int line) {
            messages.add(new ValidationMessage(Severity.ERROR, code, message, line));
        }

        private void warn(String code, String message, int line) {
            messages.add(new ValidationMessage(Severity.WARNING, code, message, line));
        }

        private int leadingIndent(String raw, int lineNo) {
            int count = 0;
            boolean tabWarned = false;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == ' ') {
                    count++;
                } else if (c == '\t') {
                    if (!tabWarned) {
                        warn("TAB_INDENT", "Tab used for indentation; spaces are recommended.", lineNo);
                        tabWarned = true;
                    }
                    count++;
                } else {
                    break;
                }
            }
            return count;
        }

        private static String describe(SchemaNode node) {
            return node.getName().isEmpty() ? "<root>" : node.getName();
        }
    }

    // ---- static text helpers --------------------------------------------

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Returns the tag name if {@code s} is the opening of a text block ({@code <<TAG}
     * alone on the line, no whitespace inside the tag), else {@code null}.
     */
    static String parseOpeningTag(String s) {
        if (s.length() < 3 || s.charAt(0) != '<' || s.charAt(1) != '<') {
            return null;
        }
        String tag = s.substring(2);
        return validTag(tag) ? tag : null;
    }

    /**
     * Returns the tag name if {@code s} is the closing of a text block ({@code TAG>>}
     * alone on the line), else {@code null}.
     */
    static String parseClosingTag(String s) {
        int len = s.length();
        if (len < 3 || s.charAt(len - 1) != '>' || s.charAt(len - 2) != '>') {
            return null;
        }
        String tag = s.substring(0, len - 2);
        return validTag(tag) ? tag : null;
    }

    private static boolean validTag(String tag) {
        if (tag.isEmpty()) {
            return false;
        }
        for (int i = 0; i < tag.length(); i++) {
            char c = tag.charAt(i);
            if (c == ' ' || c == '\t' || c == '<' || c == '>') {
                return false;
            }
        }
        return true;
    }

    /** True when {@code s} ends with a colon that is not escaped by a backslash. */
    static boolean endsWithUnescapedColon(String s) {
        int len = s.length();
        if (len == 0 || s.charAt(len - 1) != ':') {
            return false;
        }
        int backslashes = 0;
        int i = len - 2;
        while (i >= 0 && s.charAt(i) == '\\') {
            backslashes++;
            i--;
        }
        return backslashes % 2 == 0;
    }
}
