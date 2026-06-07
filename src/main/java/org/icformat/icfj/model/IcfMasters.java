package org.icformat.icfj.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@code @masters} section of an ICF document: a typed collection of
 * reusable master rows, organized by master type name (e.g. {@code Vendor},
 * {@code Project}). See specification section 13.
 *
 * <p>Each entry is an {@link IcfObject} whose fields are defined by the matching
 * schema node under the top-level {@code masters:} container. The first field
 * of every master row is the primary key (per spec) and is what
 * {@link #find(String, String)} matches on.
 *
 * <p>String values shaped like {@code "Vendor:VEN001"} are master references;
 * {@link #resolveReference(String)} looks them up.
 */
public final class IcfMasters {

    /** The reserved name of the schema's top-level master-data container. */
    public static final String MASTERS_NODE_NAME = "masters";

    private final Map<String, IcfArray> entriesByType = new LinkedHashMap<>();

    public boolean isEmpty() {
        return entriesByType.isEmpty();
    }

    public int typeCount() {
        return entriesByType.size();
    }

    public int totalEntryCount() {
        int n = 0;
        for (IcfArray a : entriesByType.values()) {
            n += a.size();
        }
        return n;
    }

    public Set<String> getTypes() {
        return Collections.unmodifiableSet(entriesByType.keySet());
    }

    public boolean hasType(String typeName) {
        return entriesByType.containsKey(typeName);
    }

    /** All entries declared for a given type, or {@code null} if the type is absent. */
    public IcfArray getType(String typeName) {
        return entriesByType.get(typeName);
    }

    public Map<String, IcfArray> asMap() {
        return Collections.unmodifiableMap(entriesByType);
    }

    /**
     * Returns the array for {@code typeName}, creating an empty one if absent.
     * Useful for building masters programmatically.
     */
    public IcfArray putType(String typeName) {
        IcfArray array = entriesByType.get(typeName);
        if (array == null) {
            array = IcfNode.array();
            entriesByType.put(typeName, array);
        }
        return array;
    }

    /** Appends a fresh empty entry to {@code typeName} and returns it to be populated. */
    public IcfObject addEntry(String typeName) {
        IcfObject entry = IcfNode.object();
        putType(typeName).add(entry);
        return entry;
    }

    /**
     * Looks up a master entry by type and primary key (the value of its first field).
     * Returns {@code null} when the type is absent or no entry matches.
     */
    public IcfObject find(String typeName, String primaryKey) {
        IcfArray array = entriesByType.get(typeName);
        if (array == null || primaryKey == null) {
            return null;
        }
        for (IcfNode element : array.elements()) {
            if (!element.isObject()) {
                continue;
            }
            IcfObject row = (IcfObject) element;
            List<String> names = row.fieldNames();
            if (names.isEmpty()) {
                continue;
            }
            if (primaryKey.equals(row.path(names.get(0)).asText())) {
                return row;
            }
        }
        return null;
    }

    /**
     * Resolves a {@code "Type:Id"} master reference. Returns the matching entry,
     * or {@code null} if the reference is malformed or unresolved.
     */
    public IcfObject resolveReference(String reference) {
        if (reference == null) {
            return null;
        }
        int colon = reference.indexOf(':');
        if (colon <= 0 || colon == reference.length() - 1) {
            return null;
        }
        return find(reference.substring(0, colon), reference.substring(colon + 1));
    }

    @Override
    public String toString() {
        return "IcfMasters" + entriesByType.keySet();
    }
}
