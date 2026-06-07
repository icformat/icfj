package org.icformat.icfj.model;

import java.util.Objects;

/**
 * A scalar text value. The empty string is a legal value and is distinct from
 * {@link IcfNull} (ICF specification sections 15 and 16).
 */
public final class IcfString extends IcfNode {

    private final String value;

    public IcfString(String value) {
        this.value = value == null ? "" : value;
    }

    @Override
    public Type getType() {
        return Type.STRING;
    }

    @Override
    public boolean isString() {
        return true;
    }

    @Override
    public String textValue() {
        return value;
    }

    @Override
    public String asText(String defaultValue) {
        return value;
    }

    @Override
    protected void writeJson(StringBuilder sb, boolean pretty, int depth) {
        writeJsonString(sb, value);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof IcfString && value.equals(((IcfString) o).value);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(value);
    }
}
