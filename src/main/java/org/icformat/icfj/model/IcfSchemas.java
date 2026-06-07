package org.icformat.icfj.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A keyed collection of {@link IcfSchema}s &mdash; one per {@code @schema id=...}
 * directive in the document (spec §7 "Multiple Schema Definitions").
 *
 * <p>A schema declared without an {@code id=} attribute is stored under the
 * {@linkplain #DEFAULT_ID empty string}. The {@link #getDefault() default
 * schema} is the empty-id schema if present, otherwise the first schema added.
 *
 * <p>Records select a schema via their {@code schema=} attribute; records with
 * no such attribute use the default.
 */
public final class IcfSchemas {

    /** The id used for an {@code @schema} directive that has no explicit id. */
    public static final String DEFAULT_ID = "";

    private final Map<String, IcfSchema> byId = new LinkedHashMap<>();

    public boolean isEmpty() {
        return byId.isEmpty();
    }

    public int size() {
        return byId.size();
    }

    public Set<String> ids() {
        return Collections.unmodifiableSet(byId.keySet());
    }

    public boolean has(String id) {
        return byId.containsKey(id == null ? DEFAULT_ID : id);
    }

    /** Returns the schema for the given id (or {@code null}). {@code null} id maps to {@link #DEFAULT_ID}. */
    public IcfSchema get(String id) {
        return byId.get(id == null ? DEFAULT_ID : id);
    }

    /**
     * Returns the default schema: the entry under {@link #DEFAULT_ID} if present,
     * otherwise the first entry. {@code null} when the collection is empty.
     */
    public IcfSchema getDefault() {
        IcfSchema anonymous = byId.get(DEFAULT_ID);
        if (anonymous != null) {
            return anonymous;
        }
        return byId.isEmpty() ? null : byId.values().iterator().next();
    }

    public Map<String, IcfSchema> asMap() {
        return Collections.unmodifiableMap(byId);
    }

    /** Stores {@code schema} under {@code id} (null id → {@link #DEFAULT_ID}). Returns it. */
    public IcfSchema add(String id, IcfSchema schema) {
        byId.put(id == null ? DEFAULT_ID : id, schema);
        return schema;
    }

    /** Returns the schema under {@code id}, creating an empty one if absent. */
    public IcfSchema getOrCreate(String id) {
        String key = id == null ? DEFAULT_ID : id;
        IcfSchema schema = byId.get(key);
        if (schema == null) {
            schema = new IcfSchema();
            byId.put(key, schema);
        }
        return schema;
    }

    @Override
    public String toString() {
        return "IcfSchemas" + byId.keySet();
    }
}
