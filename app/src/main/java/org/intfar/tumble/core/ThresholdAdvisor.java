package org.intfar.tumble.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Suggests a trigger level from what the phone feels while the machine is running. */
public final class ThresholdAdvisor {
    /** Clearly above a still phone, which reads up to about 10 mg. */
    static final int MIN_SUGGESTION_MG = 15;
    /** Shaking weaker than this is too close to the lowest suggestion to rely on. */
    static final double MIN_LEVEL_MG = 20;
    static final int MIN_READINGS = 10;

    private ThresholdAdvisor() {
    }

    /**
     * Suggests half the typical level, which leaves room for gentler moments in the
     * cycle, but never so little that a still phone would count as shaking.
     *
     * @return the suggestion, or 0 if there's too little shaking to go by
     */
    public static int suggest(List<Double> recentLevels) {
        if (recentLevels.size() < MIN_READINGS) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(recentLevels);
        Collections.sort(sorted);
        double median = sorted.get(sorted.size() / 2);
        return median < MIN_LEVEL_MG
                ? 0 : Math.max(MIN_SUGGESTION_MG, (int) Math.round(median / 2));
    }
}
