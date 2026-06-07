package org.icformat.icfj.parser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /** Highest ICF spec version this parser implements. See spec §23. */
    public static final int SUPPORTED_MAJOR_VERSION = 1;
    public static final int SUPPORTED_MINOR_VERSION = 0;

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

    /** Mutable state for a single parse. */
    private static final class Job {

        final String text;
        final List<ValidationMessage> messages = new ArrayList<>();
        final IcfMetadata metadata = new IcfMetadata();
        final IcfSchemas schemas = new IcfSchemas();
        final IcfMasters masters = new IcfMasters();
        final List<IcfRecord> records = new ArrayList<>();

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
        final Deque<DataFrame> dataStack = new ArrayDeque<>();

        // Current master type being filled within @masters.
        String currentMasterType;
        SchemaNode currentMasterTypeSchema;
        IcfArray currentMasterTypeArray;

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

                int indent = leadingIndent(raw, lineNo);
                String content = raw.trim();
                if (content.isEmpty()) {
                    continue; // blank lines are ignored
                }

                if (content.charAt(0) == '@') {
                    handleDirective(content, lineNo);
                } else if (section == Section.METADATA) {
                    handleMetadataLine(content, lineNo);
                } else if (section == Section.SCHEMA) {
                    handleSchemaLine(content, indent, lineNo);
                } else if (section == Section.MASTERS) {
                    handleMastersLine(content, lineNo);
                } else if (section == Section.DATA) {
                    ensureRecord(lineNo);
                    handleDataLine(content, indent, lineNo);
                } else {
                    error("STRAY_LINE", "Content found before the @schema section.", lineNo);
                }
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

        // ---- directives -------------------------------------------------

        private void handleDirective(String content, int lineNo) {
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
                        checkVersion(value, lineNo);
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
            if (content.charAt(0) == '[') {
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
            SchemaNode node = new SchemaNode(nodeName, collection);
            parent.addChild(node);
            schemaStack.push(new SchemaFrame(indent, node));
        }

        private void popSchemaTo(int indent) {
            while (schemaStack.size() > 1 && schemaStack.peek().indent >= indent) {
                schemaStack.pop();
            }
        }

        // ---- data -------------------------------------------------------

        private void handleDataLine(String content, int indent, int lineNo) {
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
                applyRow(owner, values, lineNo);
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
                IcfArray array = IcfNode.array();
                parentObject.set(name, array);
                DataFrame frame = new DataFrame(indent, childSchema, array);
                applyRow(frame, values, lineNo);
            } else {
                IcfObject object = IcfNode.object();
                parentObject.set(name, object);
                DataFrame frame = new DataFrame(indent, childSchema, object);
                applyRow(frame, values, lineNo);
            }
        }

        private void applyRow(DataFrame owner, List<String> values, int lineNo) {
            SchemaNode node = owner.schemaNode;
            if (node.isCollection()) {
                IcfArray array = (IcfArray) owner.container;
                array.add(buildRowObject(node, values, lineNo));
            } else {
                IcfObject object = (IcfObject) owner.container;
                if (object.size() > 0) {
                    error("MULTIPLE_ROWS_FOR_OBJECT",
                            "Object '" + node.getName() + "' has more than one data row.", lineNo);
                }
                fillRowObject(object, node, values, lineNo);
            }
        }

        private IcfObject buildRowObject(SchemaNode node, List<String> values, int lineNo) {
            IcfObject object = IcfNode.object();
            fillRowObject(object, node, values, lineNo);
            return object;
        }

        private void fillRowObject(IcfObject object, SchemaNode node, List<String> values, int lineNo) {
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
            applyRow(owner, java.util.Collections.singletonList(text), lineNo);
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
            dataStack.clear();
            dataStack.push(new DataFrame(-1, null, currentRecordData));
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
                records.add(new IcfRecord(currentRecordAttrs, currentRecordData));
                currentRecordAttrs = null;
                currentRecordData = null;
                currentRecordSchema = null;
                dataStack.clear();
            }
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
            currentMasterType = null;
            currentMasterTypeSchema = null;
            currentMasterTypeArray = null;
        }

        private void handleMastersLine(String content, int lineNo) {
            char first = content.charAt(0);
            if (first == '=' || first == '-') {
                List<String> values = IcfEscaper.splitAndUnescape(content.substring(1), delimiter, escape);
                if (currentMasterType == null) {
                    error("ROW_WITHOUT_MASTER_TYPE",
                            "Master row has no enclosing type declaration.", lineNo);
                    return;
                }
                IcfObject row = IcfNode.object();
                fillRowObject(row, currentMasterTypeSchema, values, lineNo);
                currentMasterTypeArray.add(row);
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

            SchemaNode typeSchema = findMasterTypeSchema(name);
            if (typeSchema == null) {
                error("UNKNOWN_MASTER_TYPE",
                        "Master type '" + name + "' is not declared in any schema (neither under '"
                                + IcfMasters.MASTERS_NODE_NAME + "' nor as a top-level type).", lineNo);
                typeSchema = new SchemaNode(name, false);
            }

            currentMasterType = name;
            currentMasterTypeSchema = typeSchema;
            currentMasterTypeArray = masters.putType(name);
        }

        /**
         * Resolves a master-type schema by name. Searches every schema in the
         * document &mdash; first the legacy {@code masters:} container (spec §13),
         * then each schema's top-level nodes (the new style from spec §20 where
         * masters live in a dedicated {@code @schema id=Masters} block), and
         * finally falls back to a shared {@code index} / {@code index[]} schema
         * node (ICX spec §5 preferred format).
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
            return findSharedIndexSchema(typeName);
        }

        /**
         * Returns a synthetic schema node using the shared {@code index} / {@code index[]}
         * declaration's fields (ICX spec §5), or {@code null} when no such shared schema
         * is declared.
         */
        private SchemaNode findSharedIndexSchema(String typeName) {
            for (IcfSchema s : schemas.asMap().values()) {
                SchemaNode index = s.getTopLevelNode("index");
                if (index != null && !index.getFields().isEmpty()) {
                    SchemaNode synthetic = new SchemaNode(typeName, index.isCollection());
                    synthetic.setFields(new ArrayList<>(index.getFields()));
                    return synthetic;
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
            if (!sawSchema) {
                error("NO_SCHEMA", "Document has no @schema section.", 0);
            } else if (allSchemasEmpty()) {
                warn("EMPTY_SCHEMA", "The @schema section declares no objects.", 0);
            }
            if (!sawData) {
                warn("NO_DATA", "Document has no @data section.", 0);
            }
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
