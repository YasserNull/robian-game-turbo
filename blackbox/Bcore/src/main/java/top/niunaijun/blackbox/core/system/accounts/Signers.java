package top.niunaijun.blackbox.core.system.accounts;

import java.util.Arrays;

/** Compares who signed two apps. */
final class Signers {
    private Signers() {
    }

    /**
     * Whether the newest key of one app is among those of the other. A maker can change its key, and
     * an app then lists the former ones first: Play services are at their third, the Play Store still
     * at the first.
     */
    static boolean areOfOneMaker(Object[] one, Object[] other) {
        if (one == null || other == null || one.length == 0 || other.length == 0) return false;
        return Arrays.asList(one).contains(other[other.length - 1]) || Arrays.asList(other).contains(one[one.length - 1]);
    }
}
