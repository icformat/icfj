package org.icformat.icfj.model;

/**
 * Sentinel returned by {@code path(...)} navigation when a field or index is
 * absent, allowing chained access without {@code null} checks. Singleton.
 *
 * <p>It is not a real data value: it should never be stored in a document and
 * serializes to {@code null} only as a defensive fallback.
 */
public final class IcfMissing extends IcfNode {

    public static final IcfMissing INSTANCE = new IcfMissing();

    private IcfMissing() {
    }

    @Override
    public Type getType() {
        return Type.MISSING;
    }

    @Override
    public boolean isMissing() {
        return true;
    }

    @Override
    protected void writeJson(StringBuilder sb, boolean pretty, int depth) {
        sb.append("null");
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof IcfMissing;
    }

    @Override
    public int hashCode() {
        return 1;
    }
}
