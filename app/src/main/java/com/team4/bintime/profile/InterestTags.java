package com.team4.bintime.profile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Profile storage uses plain tags; filter/card chips use one leading #. */
public final class InterestTags {
    private InterestTags() {}
    public static List<String> plain(Collection<String> tags) {
        Set<String> result = new LinkedHashSet<>();
        if (tags != null) for (String tag : tags) {
            if (tag == null) continue;
            String value = tag.trim().replaceFirst("^#+", "").trim();
            if (!value.isEmpty()) result.add(value);
        }
        return new ArrayList<>(result);
    }
    public static List<String> chips(Collection<String> tags) {
        List<String> result = plain(tags);
        for (int i = 0; i < result.size(); i++) result.set(i, "#" + result.get(i));
        return result;
    }
}
