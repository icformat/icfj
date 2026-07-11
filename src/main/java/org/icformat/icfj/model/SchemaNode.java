package org.icformat.icfj.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A node in the ICF schema tree.
 *
 * <p>A node is one of:
 * <ul>
 *   <li>a <b>container</b> &mdash; it has {@linkplain #getChildren() child nodes}
 *       and maps to a nested JSON object; its {@linkplain #getFields() field list}
 *       (if any) simply enumerates the child names;</li>
 *   <li>a <b>leaf object</b> &mdash; no children, declared scalar
 *       {@linkplain #getFields() fields}, filled by a single {@code = row};</li>
 *   <li>a <b>leaf collection</b> ({@code Name[]:}) &mdash; no children, declared
 *       scalar fields, filled by zero or more {@code = rows} and mapped to a JSON array.</li>
 * </ul>
 *
 * <p>Since ICF 1.1 a node may also carry <b>schema annotations</b> (spec §25&ndash;§32):
 * an ordered map of annotation name (without the leading {@code !}) to its raw entry
 * strings. {@link #getAnnotations()} is the round-trip source of truth;
 * {@link #getIndexes()}, {@link #getDefaults()}, {@link #getConstraints()} and
 * {@link #getExpressions()} are parsed convenience views of the four standard names.
 */
public final class SchemaNode {

    /** Standard schema annotation name: logical indexes (spec §27). */
    public static final String ANNOTATION_INDEXES = "indexes";
    /** Standard schema annotation name: default field values (spec §28). */
    public static final String ANNOTATION_DEFAULTS = "defaults";
    /** Standard schema annotation name: validation constraints (spec §29). */
    public static final String ANNOTATION_CONSTRAINTS = "constraints";
    /** Standard schema annotation name: derived field expressions (spec §30). */
    public static final String ANNOTATION_EXPRESSIONS = "expressions";

    private String name;
    private boolean collection;
    private final List<String> fields = new ArrayList<>();
    private final Map<String, SchemaNode> children = new LinkedHashMap<>();
    // Lazily created so annotation-free schemas (all of v1.0) pay nothing.
    private Map<String, List<String>> annotations;

    public SchemaNode(String name, boolean collection) {
        this.name = name;
        this.collection = collection;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    /** Whether this node was declared as a collection ({@code Name[]:}). */
    public boolean isCollection() {
        return collection;
    }

    public void setCollection(boolean collection) {
        this.collection = collection;
    }

    /** A node with no children is a leaf whose {@link #getFields()} are scalar values. */
    public boolean isLeaf() {
        return children.isEmpty();
    }

    /** Declared field names, in order. Mutable. */
    public List<String> getFields() {
        return fields;
    }

    public void setFields(List<String> newFields) {
        fields.clear();
        if (newFields != null) {
            fields.addAll(newFields);
        }
    }

    public Map<String, SchemaNode> getChildren() {
        return Collections.unmodifiableMap(children);
    }

    public SchemaNode getChild(String childName) {
        return children.get(childName);
    }

    public boolean hasChild(String childName) {
        return children.containsKey(childName);
    }

    public void addChild(SchemaNode child) {
        children.put(child.getName(), child);
    }

    // ---- schema annotations (spec §25–§32, since ICF 1.1) ----------------

    /** Whether this node carries at least one schema annotation. */
    public boolean hasAnnotations() {
        return annotations != null && !annotations.isEmpty();
    }

    /**
     * All schema annotations, in declaration order: annotation name (without the
     * leading {@code !}) &rarr; raw entry strings (comma-split, unescaped). This
     * map is the round-trip source of truth. Unmodifiable view; mutate through
     * {@link #addAnnotationEntry(String, String)}.
     */
    public Map<String, List<String>> getAnnotations() {
        if (annotations == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(annotations);
    }

    /** Raw entries of one annotation, or an empty list when absent. Unmodifiable. */
    public List<String> getAnnotation(String annotationName) {
        if (annotations == null) {
            return Collections.emptyList();
        }
        List<String> entries = annotations.get(annotationName);
        return entries == null ? Collections.emptyList() : Collections.unmodifiableList(entries);
    }

    /**
     * Appends one raw entry to the named annotation, creating it if absent.
     * A second block of the same annotation name merges entries (spec §25).
     */
    public void addAnnotationEntry(String annotationName, String entry) {
        declareAnnotation(annotationName).add(entry);
    }

    /**
     * Ensures the named annotation exists (possibly with zero entries) and
     * returns its live entry list. Lets an entry-less {@code !name:} block
     * survive round-trips.
     */
    public List<String> declareAnnotation(String annotationName) {
        if (annotations == null) {
            annotations = new LinkedHashMap<>();
        }
        return annotations.computeIfAbsent(annotationName, k -> new ArrayList<>());
    }

    /**
     * The {@code !indexes} entries (spec §27), e.g. {@code ["empid", "department+empid"]}.
     * Empty when the annotation is absent.
     */
    public List<String> getIndexes() {
        return getAnnotation(ANNOTATION_INDEXES);
    }

    /**
     * The {@code !defaults} entries (spec §28) parsed as {@code field → value}
     * from their {@code k=v} form. Entries without {@code =} are skipped here
     * (but preserved in {@link #getAnnotations()}). Ordered; empty when absent.
     */
    public Map<String, String> getDefaults() {
        return parseAssignments(getAnnotation(ANNOTATION_DEFAULTS));
    }

    /**
     * The {@code !constraints} entries (spec §29) parsed as
     * {@code field → list<keyword>} from their {@code field:keyword} form.
     * Entries without {@code :} are skipped here (but preserved raw). Ordered.
     */
    public Map<String, List<String>> getConstraints() {
        Map<String, List<String>> constraints = new LinkedHashMap<>();
        for (String entry : getAnnotation(ANNOTATION_CONSTRAINTS)) {
            int colon = entry.indexOf(':');
            if (colon <= 0 || colon == entry.length() - 1) {
                continue;
            }
            String field = entry.substring(0, colon).trim();
            String keyword = entry.substring(colon + 1).trim();
            constraints.computeIfAbsent(field, k -> new ArrayList<>()).add(keyword);
        }
        return constraints;
    }

    /**
     * The {@code !expressions} entries (spec §30) parsed as
     * {@code field → expression}; the first {@code =} splits. The library never
     * evaluates expressions (spec §66: evaluation is optional and application-side).
     */
    public Map<String, String> getExpressions() {
        return parseAssignments(getAnnotation(ANNOTATION_EXPRESSIONS));
    }

    private static Map<String, String> parseAssignments(List<String> entries) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String entry : entries) {
            int eq = entry.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            map.put(entry.substring(0, eq).trim(), entry.substring(eq + 1).trim());
        }
        return map;
    }

    @Override
    public String toString() {
        return "SchemaNode{" + name + (collection ? "[]" : "")
                + ", fields=" + fields + ", children=" + children.keySet() + '}';
    }
}
