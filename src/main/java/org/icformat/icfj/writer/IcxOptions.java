package org.icformat.icfj.writer;

import java.util.List;
import java.util.function.Function;

import org.icformat.icfj.IcfRecord;

/**
 * Options for {@link IcxGenerator} (ICX spec v1.2 §7&ndash;§8). Mirrors
 * icf.js's {@code IcxGenerateOptions}. Fluent setters return {@code this}.
 *
 * <ul>
 *   <li>{@link #harvestTags(boolean)} &mdash; harvest typed master references
 *       from every index row as {@code Tags} (default {@code true}).</li>
 *   <li>{@link #tagProvider(Function)} &mdash; supplies additional application
 *       tags for a record; appended after the harvested tags (de-duplicated,
 *       order preserving). Applies to {@code @data} records only.</li>
 *   <li>{@link #summaryProvider(Function)} &mdash; supplies the {@code Summary}
 *       for a record; a non-null result wins over the record's
 *       {@code summary=} attribute. Applies to {@code @data} records only
 *       &mdash; master entries have no attributes and get an empty summary.</li>
 * </ul>
 */
public final class IcxOptions {

    private boolean harvestTags = true;
    private Function<IcfRecord, String> summaryProvider;
    private Function<IcfRecord, List<String>> tagProvider;

    public static IcxOptions defaults() {
        return new IcxOptions();
    }

    /** Whether typed master references are harvested as {@code Tags} (ICX v1.2 §7). Default {@code true}. */
    public boolean isHarvestTagsEnabled() {
        return harvestTags;
    }

    public IcxOptions harvestTags(boolean enabled) {
        this.harvestTags = enabled;
        return this;
    }

    /** The application summary provider, or {@code null} when none is configured. */
    public Function<IcfRecord, String> getSummaryProvider() {
        return summaryProvider;
    }

    public IcxOptions summaryProvider(Function<IcfRecord, String> provider) {
        this.summaryProvider = provider;
        return this;
    }

    /** The application tag provider, or {@code null} when none is configured. */
    public Function<IcfRecord, List<String>> getTagProvider() {
        return tagProvider;
    }

    public IcxOptions tagProvider(Function<IcfRecord, List<String>> provider) {
        this.tagProvider = provider;
        return this;
    }
}
