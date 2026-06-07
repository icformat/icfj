package org.icformat.icfj.model;

/**
 * An explicit {@code null} value (ICF specification section 16). Singleton.
 */
public final class IcfNull extends IcfNode {

    public static final IcfNull INSTANCE = new IcfNull();

    private IcfNull() {
    }

    @Override
    public Type getType() {
        return Type.NULL;
    }

    @Override
    public boolean isNull() {
        return true;
    }

    @Override
    protected void writeJson(StringBuilder sb, boolean pretty, int depth) {
        sb.append("null");
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof IcfNull;
    }

    @Override
    public int hashCode() {
        return 0;
    }
}
