package org.icformat.icfj;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.icformat.icfj.model.IcfObject;

/**
 * A single {@code @record} from an ICF document: its attributes (declared on the
 * {@code @record} line, e.g. {@code id=D001 revision=3}) plus its data as a
 * native {@link IcfObject}.
 */
public final class IcfRecord {

    private final Map<String, String> attributes;
    private final IcfObject data;

    public IcfRecord(Map<String, String> attributes, IcfObject data) {
        this.attributes = Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
        this.data = data;
    }

    /** Attributes from the {@code @record} line, in declaration order. */
    public Map<String, String> getAttributes() {
        return attributes;
    }

    public String getAttribute(String name) {
        return attributes.get(name);
    }

    /** Convenience accessor for the reserved {@code id} attribute, or {@code null}. */
    public String getId() {
        return attributes.get("id");
    }

    /** Convenience accessor for the reserved {@code uuid} attribute, or {@code null}. */
    public String getUuid() {
        return attributes.get("uuid");
    }

    /** Convenience accessor for the reserved {@code created} attribute, or {@code null}. */
    public String getCreated() {
        return attributes.get("created");
    }

    /** Convenience accessor for the reserved {@code modified} attribute, or {@code null}. */
    public String getModified() {
        return attributes.get("modified");
    }

    /** Convenience accessor for the reserved {@code revision} attribute, or {@code null}. */
    public String getRevision() {
        return attributes.get("revision");
    }

    /**
     * Convenience accessor for the reserved {@code schema} attribute (spec §11).
     * Returns the schema id this record belongs to, or {@code null} when no
     * {@code schema=} attribute was specified.
     */
    public String getSchemaId() {
        return attributes.get("schema");
    }

    /** The record body as a native ICF object. */
    public IcfObject getData() {
        return data;
    }

    @Override
    public String toString() {
        return "IcfRecord{attributes=" + attributes + ", data=" + data + '}';
    }
}
