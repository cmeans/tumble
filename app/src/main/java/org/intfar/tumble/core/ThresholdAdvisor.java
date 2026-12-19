package org.intfar.tumble.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Suggests a trigger level from what the phone feels while the machine is running. */
public final class ThresholdAdvisor {
    /** Below this, the phone is feeling little more than its own sensor noise. */
    static final double MIN_LEVEL_MG = 15;
    static final int MIN_READINGS = 10;

    private ThresholdAdvisor() {
    }

    /**
     * Suggests half the typical level, which leaves room for gentler moments in the
     * cycle without getting close to stillness.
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
        return median < MIN_LEVEL_MG ? 0 : (int) Math.round(median / 2);
    }
}
