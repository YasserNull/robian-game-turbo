#pragma once
// Output pacing of frame generation (pure functions, host-testable).
#include <algorithm>
#include <cmath>
#include <cstdint>

namespace framegen {

struct PhasePlan {
    int phases;      // frames shown per real frame, the real one included
    int64_t stepNs;  // spacing of those frames on the display, 0 = present at once
};

// The game's frame rate comes first: it is never paced to the display. Every
// real frame gets the full multiplier, spread evenly over the game's own
// frame period (or its frame cap, when that is longer). Frames the display
// cannot show are dropped by the compositor, never held back from the game.
inline PhasePlan planPhases(int multiplier, double periodNs, int64_t sourceCapNs, bool canInterpolate) {
    const int requested = std::max(1, multiplier);
    if (requested <= 1 || !canInterpolate) return {1, 0};
    const double source = std::max(periodNs, double(std::max<int64_t>(0, sourceCapNs)));
    return {requested, source > 0.0 ? int64_t(source / requested) : 0};
}

// Generated frames per real frame that the presenter can keep up with.
// Skipped real frames mean the next pair spans several game frames, whose
// motion is too large to interpolate cleanly. A single skip is often only
// uneven game frame timing, so the budget drops by one only when kDropSkips
// of the last kWindow real frames were skipped. It never drops below x2
// (with frame generation on, x1 would generate nothing) and climbs back by
// one after `recovery` frames without a skip, up to the requested phases.
// A drop soon after a raise (within kSettle frames) means the raise did not
// hold: the wait before the next raise doubles, up to kMaxRecovery, so the
// level settles instead of swinging (each change of cadence reads as a
// stutter). kCalm frames without a drop reset the wait.
struct PhaseBudget {
    static constexpr int kWindow = 30;
    static constexpr int kDropSkips = 3;
    static constexpr int kRecovery = 20;
    static constexpr int kMaxRecovery = 160;
    static constexpr int kSettle = 60;
    static constexpr int kCalm = 300;
    int budget = 0, requested = 0, clean = 0;
    int recovery = kRecovery, sinceRaise = kSettle, sinceDrop = kCalm;
    uint32_t history = 0;  // one bit per real frame: 1 = frames were skipped before it

    int update(int phases, int skipped) {
        if (phases != requested) {
            requested = phases;
            budget = phases;
            clean = 0;
            history = 0;
            recovery = kRecovery;
            sinceRaise = kSettle;
            sinceDrop = kCalm;
        }
        const int floor = std::min(2, requested);
        sinceRaise = std::min(sinceRaise + 1, kSettle);
        sinceDrop = std::min(sinceDrop + 1, kCalm);
        if (sinceDrop >= kCalm) recovery = kRecovery;
        history = ((history << 1) | (skipped > 0 ? 1u : 0u)) & ((1u << kWindow) - 1u);
        if (__builtin_popcount(history) >= kDropSkips) {
            if (budget > floor) {
                --budget;
                if (sinceRaise < kSettle) recovery = std::min(recovery * 2, kMaxRecovery);
                sinceDrop = 0;
            }
            history = 0;
            clean = 0;
        } else if (skipped > 0) {
            clean = 0;
        } else if (budget < requested && ++clean >= recovery) {
            ++budget;
            clean = 0;
            sinceRaise = 0;
        }
        return std::clamp(budget, floor, requested);
    }
};

// Frame generation modes, chosen in the app and changed while a game runs.
// Every mode shows the in-between frames at the window's full resolution.
//  * Quality: every in-between frame the multiplier and the cap allow.
//  * Game first: GameFirst below keeps the game's own frame rate.
enum Mode { kModeQuality = 0, kModeGameFirst = 1, kModes };

// Game first: keeps the game running at the rate it has without frame
// generation. In-between frames share the GPU with the game; at render
// distance 32 Minecraft (Vulkan) went from 60 to 30 real frames a second at
// x2 and lost more at x8, which then looked less smooth than no generation.
//  * Baseline: for kProbeFrames real frames generation pauses and the game's
//    own frame period is measured (the first kProbeSettle frames are not
//    counted, while the game speeds up and the smoothed period follows it:
//    a quarter per frame, so 3% of the old period is left after 12). This
//    runs when the mode starts and again every kReprobeFrames real frames,
//    as the scene changes the game's own rate.
//  * Every kCheckFrames real frames the game's frame period over those
//    frames is compared with the baseline. More than kSlowdown slower takes
//    one step down: one in-between frame fewer, never below x2. The
//    resolution never changes. Within kRoom of the baseline for
//    `raiseChecks` checks in a row takes one step back up. A step down at
//    the first check after a step up doubles `raiseChecks` (up to
//    kMaxRaiseChecks), so the level settles instead of swinging; kCalmChecks
//    checks without a step down reset it.
struct GameFirst {
    static constexpr int kProbeFrames = 30;
    static constexpr int kProbeSettle = 12;
    static constexpr int kReprobeFrames = 1800;
    static constexpr int kCheckFrames = 30;
    static constexpr double kSlowdown = 1.08;
    static constexpr double kRoom = 1.03;
    static constexpr int kRaiseChecks = 3;
    static constexpr int kMaxRaiseChecks = 24;
    static constexpr int kCalmChecks = 20;

    struct Plan {
        int phases;  // phases to draw for this real frame (1 while probing)
    };

    int step = 0;           // 0 = full quality; higher = cheaper
    int probeLeft = 0;      // real frames of the probe still to run
    int sinceProbe = 0;     // real frames since the last probe ended
    double baseline = 0.0;  // the game's own frame period, 0 = not measured
    double probeSum = 0.0;
    int probeCount = 0;
    double windowSum = 0.0;
    int windowCount = 0;
    int good = 0;  // checks in a row within kRoom
    int raiseChecks = kRaiseChecks;
    bool justRaised = false;
    int calm = 0;
    int stepsDown = 0, stepsUp = 0, probes = 0;  // diagnostics
    bool started = false;

    void reset() { *this = GameFirst{}; }

    // Highest step: one in-between frame fewer per step, down to x2.
    static int maxStep(int wanted) { return std::max(0, wanted - 2); }

    static Plan planFor(int step, int wanted) { return {std::max(std::min(2, wanted), wanted - step)}; }

    // Once per real frame. |wanted| is the phases the other limits allow
    // (> 1), |periodNs| the game's own frame period, smoothed.
    Plan update(int wanted, double periodNs) {
        if (!started) {
            started = true;
            probeLeft = kProbeFrames;
        }
        step = std::min(step, maxStep(wanted));
        if (probeLeft == 0 && ++sinceProbe >= kReprobeFrames) probeLeft = kProbeFrames;
        if (probeLeft > 0) {
            const int index = kProbeFrames - probeLeft;
            if (index >= kProbeSettle && periodNs > 0.0) {
                probeSum += periodNs;
                ++probeCount;
            }
            if (--probeLeft == 0) {
                if (probeCount > 0) baseline = probeSum / probeCount;
                probeSum = 0.0;
                probeCount = 0;
                sinceProbe = 0;
                windowSum = 0.0;
                windowCount = 0;
                ++probes;
            }
            return {1};
        }
        if (periodNs > 0.0) {
            windowSum += periodNs;
            ++windowCount;
        }
        if (windowCount >= kCheckFrames) {
            const double period = windowSum / windowCount;
            windowSum = 0.0;
            windowCount = 0;
            if (baseline > 0.0 && period > baseline * kSlowdown) {
                if (step < maxStep(wanted)) {
                    ++step;
                    ++stepsDown;
                    if (justRaised) raiseChecks = std::min(raiseChecks * 2, kMaxRaiseChecks);
                }
                good = 0;
                calm = 0;
            } else {
                if (++calm >= kCalmChecks) raiseChecks = kRaiseChecks;
                if (baseline > 0.0 && period <= baseline * kRoom && step > 0 && ++good >= raiseChecks) {
                    --step;
                    ++stepsUp;
                    good = 0;
                    justRaised = true;
                    return planFor(step, wanted);
                }
                if (baseline > 0.0 && period > baseline * kRoom) good = 0;
            }
            justRaised = false;
        }
        return planFor(step, wanted);
    }
};

// Frames per real frame that stay within capFps (0 = no cap), at least one: at
// 120, a game at 60 fps has room for two, at 32 fps for three. Used for the
// display's rate and by GeneratedCap. Up to kCapSlack over the cap
// is allowed: a game at 60 fps runs at 61-63 between frames, which counted as
// over 120 with x2 and turned generation off, and it stayed off until the game
// fell below 57 fps (Minecraft through Starling: 60 fps, 9 generated). The
// count changes only once the rate is past a boundary by kCapHysteresis of a
// phase, so a game hovering at one does not switch cadence back and forth.
constexpr double kCapSlack = 1.05;
constexpr double kCapHysteresis = 0.06;
inline int capPhases(int previous, float capFps, double periodNs) {
    if (capFps <= 0.f || periodNs <= 0.0) return 0;
    const double raw = double(capFps) * periodNs / 1e9 * kCapSlack;  // frames that fit per real frame
    const int phases = std::max(1, int(std::floor(raw + 1e-9)));
    if (previous > 0 && phases != previous && std::fabs(raw - double(std::max(phases, previous))) < kCapHysteresis)
        return previous;
    return phases;
}

// The most in-between frames a second. The game's own frames do not count: a
// game at 30 fps under a cap of 30 gets one in-between frame for each of its
// own, under a cap of 10 one for every third. Whole frames per pair are the
// same for every pair, so the cadence is even.
struct GeneratedCap {
    int count = 0;          // in-between frames a pair, at least one; 0 = no cap
    double perFrame = 0.0;  // earned by each game frame
    double credit = 0.0;    // earned and not drawn yet

    // The phases the cap leaves for a game frame, 0 = no cap.
    int phases(float capFps, double periodNs) {
        count = capPhases(count, capFps, periodNs);
        if (count == 0) return 0;
        const double raw = double(capFps) * periodNs / 1e9;
        perFrame = std::max(raw, std::floor(raw * kCapSlack + 1e-9));
        return count + 1;
    }
    // In-between frames this pair may have; |spanNs|: between its game frames.
    int earn(int64_t spanNs, double periodNs) {
        if (count == 0) return 1 << 20;
        const double frames = periodNs > 0.0 ? std::max(1.0, std::round(double(spanNs) / periodNs)) : 1.0;
        credit = std::min(credit, 1.0) + perFrame * frames;
        return int(credit + 1e-6);
    }
    void spend(int frames) { credit = count == 0 ? 0.0 : credit - frames; }
    // Whether it allows a frame for each of the |refreshes| of a game frame. If not, none is
    // drawn beyond the display's rate: it waits for a pair with a refresh to show it on.
    bool fills(int refreshes) const { return count == 0 || perFrame >= double(refreshes - 1); }
    // Whether the next pair gets one, after |frames| more for this one.
    bool nextPair(int frames) const { return count == 0 || credit - frames + perFrame + 1e-6 >= 1.0; }
};

// Frames beyond one per refresh, drawn when the generated cap is above both
// this and the display's rate, or off.
constexpr float kDefaultCapFps = 120.f;

// Keeps the presenter up with the game, also with Force generation. Behind it,
// game frames are replaced before they are taken in: a 60 fps game was then
// interpolated between pictures 130 to 180 ms apart, 220 ms late, while its
// own counter still said 60. GPU timers cannot foresee that (on an Adreno 750
// they miss most of the work), so the load follows from the game frames lost:
//   above 0   that many extra frames a refresh (Extras)
//   0         a frame for every refresh
//   below 0   every second game frame, every third, while a pair spans
//             kMaxSpanNs at most; then half the frames, a quarter, down to
//             x2; then real frames only
// Force never goes below a frame for every refresh, unless the game's own
// frames fill them: a game at 1000 to 1800 fps kept the GPU busy, the presenter
// fell behind it, and the picture stood still for 250 ms at a time. Where extra
// frames are allowed, kMostExtra a refresh or more, it leaves out game frames from the start, up to
// kForcedSpanNs a pair: the analysis of one pair costs as much as five frames,
// so half the pairs make room for many more. A multiplier the display's
// refreshes can hold (x2 at 60 fps on 120 Hz) has no extra frames to draw: every
// game frame is taken in then.
// With Force they are there from the start, all the multiplier needs, whatever
// the display's rate, and they stay: game frames lost for them do not take
// them away. The display shows them only with frame blending on.
// Without it they also go when the game runs more than kSlowed slower than it did
// without them: a game that waits for the GPU loses no frame, it draws fewer.
// A drop within kFailedNs of a raise doubles the wait before the next one;
// later ones, such as a hitch of the game, do not. kCalmNs without a drop, much
// longer than the longest wait, resets it. So does a new cap or Force setting.
struct KeepUp {
    static constexpr int kMostExtra = 3;  // Force: as many as the multiplier needs (Extras::needed)
    static constexpr int kMaxStride = 8;
    static constexpr double kMaxSpanNs = 58e6, kForcedSpanNs = 40e6;
    // Game frames lost, less kLeak for each one taken in. The few that wait
    // for the presenter come and go, so they never add up to kLost.
    static constexpr double kLost = 4.0, kLeak = 1.0 / 32;
    static constexpr double kFew = 2.0;  // fewer than this do not hold up a raise
    static constexpr double kRaiseNs = 0.6e9, kMaxRaiseNs = 40e9, kFailedNs = 15e9, kCalmNs = 160e9;
    static constexpr double kSlowed = 1.2;
    static constexpr int kSettle = 8, kMeasure = 24;  // frames taken in at a level: not measured yet, enough of them

    struct Plan {
        int phases;     // frames per game frame, the real one included, of the |phases| asked for
        int stride;     // game frames from one taken in to the next
        int extra;      // extra frames a refresh
        bool generate;  // false: real frames only
    };

    int level = 0;
    double lost = 0.0;
    double raiseNs = kRaiseNs, cleanNs = 0.0, sinceDropNs = 0.0, sinceRaiseNs = 0.0;
    int lastHighest = -1;
    bool lastForce = false;
    int held = 0;                       // frames taken in at this level
    double meanNs = 0.0, freeNs = 0.0;  // the game's frame period at this level, and without extra frames
    // The period the strides follow: only a change of kChange moves it, or an
    // uneven game would swing between two of them.
    static constexpr double kChange = 0.1;
    double slowNs = 0.0, strideNs = 0.0;

    static int halvings(int phases) {
        int count = 0;
        for (; phases >= 4; phases /= 2) ++count;
        return count;
    }
    // A game as fast as the display gains nothing from fewer real frames.
    static int strides(int phases, double periodNs, double spanNs) {
        return phases < 2 || periodNs <= 0.0 ? 1 : std::clamp(int(spanNs / periodNs), 1, kMaxStride);
    }
    static int startStride(int phases, double periodNs, int highest, bool force) {
        return force && highest >= kMostExtra ? strides(phases, periodNs, kForcedSpanNs) : 1;
    }
    static int lowest(int phases, double periodNs, int highest, bool force) {
        // Force where the game alone fills the display: extra frames are the
        // only generated ones, so one a refresh stays.
        if (force && phases < 2 && highest > 0) return 1;
        const int left = strides(phases, periodNs, kMaxSpanNs) - startStride(phases, periodNs, highest, force);
        return force && phases > 1 ? -left : -left - halvings(phases) - 1;
    }
    // |highest|: the most extra frames a refresh.
    static Plan planFor(int level, int phases, double periodNs, int highest, bool force) {
        const int start = startStride(phases, periodNs, highest, force);
        if (level >= 0) return {phases, start, level, true};
        const int last = strides(phases, periodNs, kMaxSpanNs), stride = start - level;
        if (stride <= last) return {phases, stride, 0, true};
        const int halved = stride - last;
        if (halved <= halvings(phases)) return {phases >> halved, last, 0, true};
        return {1, 1, 0, false};
    }

    // |more|: the multiplier asks for more frames than the display has refreshes.
    Plan plan(int phases, int highest, bool force, bool more = true) const {
        return planFor(level, phases, strideNs, more ? highest : 0, force);
    }

    // Once per game frame taken in. |lostFrames|: game frames since the last
    // one that were not left out on purpose; |phases|: frames per game frame
    // at level 0. True: a level down, start over with the newest real frame.
    bool update(int lostFrames, int phases, double periodNs, int highest, bool force, bool more = true) {
        if ((highest > 0) != (lastHighest > 0) || force != lastForce) {
            *this = KeepUp{};
            lastForce = force;
            if (force) level = highest;
        }
        lastHighest = highest;
        // Not a new cap: the levels and waits stay when the game's rate moves
        // the multiplier past the display's.
        if (!more) highest = 0;
        slowNs = slowNs > 0.0 ? slowNs + (periodNs - slowNs) / 16.0 : periodNs;
        if (std::fabs(slowNs - strideNs) > kChange * strideNs) strideNs = slowNs;
        // Force keeps every extra frame the multiplier needs, whatever the
        // display shows: they are seen only with frame blending on.
        if (force && highest > 0) {
            level = highest;
            lost = 0.0;
            return false;
        }
        const int least = lowest(phases, strideNs, highest, force);
        level = std::clamp(level, least, highest);
        lost = std::clamp(lost + lostFrames - kLeak, 0.0, kLost);
        const double tookNs = periodNs * plan(phases, highest, force).stride;
        sinceRaiseNs += tookNs;
        if ((sinceDropNs += tookNs) >= kCalmNs) raiseNs = kRaiseNs;
        if (++held > kSettle) meanNs = meanNs > 0.0 ? meanNs + (periodNs - meanNs) / 16.0 : periodNs;
        if (level <= 0 && meanNs > 0.0) freeNs = meanNs;
        const bool slowed = !force && level > 0 && held >= kMeasure && freeNs > 0.0 && meanNs > kSlowed * freeNs;
        if ((lost >= kLost && level > least) || slowed) {
            level = force && level > 1 ? level / 2 : level - 1;
            if (sinceRaiseNs < kFailedNs) raiseNs = std::min(raiseNs * 2.0, kMaxRaiseNs);
            lost = cleanNs = sinceDropNs = meanNs = 0.0;
            held = 0;
            return true;
        }
        if (lost >= kFew) {
            cleanNs = 0.0;
        } else if ((cleanNs += tookNs) >= raiseNs && held >= kMeasure && level < highest) {
            ++level;
            cleanNs = meanNs = sinceRaiseNs = 0.0;
            held = 0;
        }
        return false;
    }
};

// Frames beyond one per refresh, drawn when the generated cap is above the
// display's rate. The display shows none of them, so KeepUp allows them only
// while no game frame is lost for them.
struct Extras {
    int count = 0;  // in the whole batch
    int most = 1;   // frames of one refresh, the one shown included

    // |wanted|: frames allowed beyond the |shown| ones, the real one included.
    // |each|: extra frames a refresh.
    static Extras plan(int wanted, int shown, int each) {
        if (wanted <= 0 || shown < 1 || each <= 0) return {};
        return {std::min(wanted, each * places(shown)), each + 1};
    }
    // The refreshes that can take extra frames.
    static int places(int shown) { return shown > 2 ? shown - 2 : 1; }
    // Extra frames a refresh for all |phases| where the display has |shown| refreshes.
    static int needed(int phases, int shown) {
        return phases <= shown ? 0 : (phases - shown + places(shown) - 1) / places(shown);
    }

    // Frames to draw for refresh |frame| (from 1) of |shown|; the last is the
    // real frame's, and gets extra ones, drawn before it, only when it is alone. The first gets no extra ones unless it
    // is the only one: the analysis ran just before it.
    int frames(int frame, int shown) const {
        if (shown == 1) return 1 + count;
        const int others = places(shown), place = shown > 2 ? frame - 1 : frame;
        if (count <= 0 || frame >= shown || place < 1) return 1;
        return 1 + std::min(most - 1, count * place / others - count * (place - 1) / others);
    }

    // Frame blending: where frame |part| of the |parts| merged into one refresh lies, in refreshes
    // from it. They lie evenly around it, so the picture does not move. |filled|: the game alone
    // fills the display, and its real frame is the refresh's own. Nothing comes after that one yet,
    // so the frames lie in the time before it; around it, over half of them were the real frame again.
    static float mergeOffset(int part, int parts, float shutter, bool filled) {
        const float share = float(part) / float(parts);
        return shutter * (filled ? share - 1.f : share - 0.5f / float(parts) - 0.5f);
    }
    // Only for a game that keeps the display's pace: a slower one has pairs with two refreshes
    // among those with one, and the picture would jump between the two ways.
    static bool fills(double periodNs, int64_t refreshNs) {
        return periodNs > 0.0 && periodNs < kCapSlack * double(refreshNs);
    }
};

// Keeps frame generation from slowing the game it runs over. In-between
// frames share the GPU with the game; when the generated cap lets more of them
// in as the game slows down, they can slow it further, and so on: Minecraft
// through Starling went from 58 to 8 real frames a second at x8, shown as
// 60-90 frames a second that moved like 8. Each time the phases rise, the
// game's frame period before the rise is kept. From kSettle real frames on,
// the next kConfirm are looked at: if the game is more than kSlowdown slower in
// most of them, the rise is undone and not tried again for `hold` real frames,
// which doubles each time a retry fails. One slow moment, the phone's own work
// for instance, is not enough. A game that is as slow without the phases was
// slow on its own: the hold ends then.
struct LoadGuard {
    static constexpr int kSettle = 30;
    static constexpr int kConfirm = 30;
    static constexpr double kSlowdown = 1.2;
    static constexpr int kHold = 90;
    static constexpr int kMaxHold = 4800;
    int limit = 0;        // most phases allowed while held, 0 = none
    int held = 0;         // real frames left in the hold
    int hold = kHold;     // length of the next hold
    int current = 0;      // phases last returned
    int lower = 0;        // phases before the rise being watched, 0 = none
    double before = 0.0;  // game frame period before that rise
    int since = 0;        // real frames since that rise, or since it was undone
    int slow = 0;         // of those looked at, the slower ones
    int trips = 0;        // rises undone so far

    int update(int wanted, double periodNs) {
        const bool slower = before > 0.0 && periodNs > before * kSlowdown;
        if (held > 0) {
            if (++since == kSettle && slower) {
                held = 1;
                hold = std::max(hold / 2, kHold);
            }
            if (--held == 0) limit = 0;
        }
        int phases = limit > 0 ? std::min(wanted, limit) : wanted;
        if (current > 0 && phases > current) {
            lower = current;
            before = periodNs;
            since = slow = 0;
        } else if (lower > 0 && phases <= lower) {
            lower = 0;  // came back down on its own
        }
        if (lower > 0 && ++since > kSettle) {
            slow += slower;
            if (since == kSettle + kConfirm) {
                if (slow * 4 >= kConfirm * 3) {
                    limit = lower;
                    ++trips;
                    held = hold;
                    hold = std::min(hold * 2, kMaxHold);
                    since = 0;
                    phases = std::min(wanted, limit);
                } else {
                    hold = kHold;
                }
                lower = 0;
            }
        }
        current = phases;
        return phases;
    }
};

// The display refresh a present should land on: the vsync nearest |desired|
// on the grid refNs + k * periodNs, and a later one than the previous
// present's target, so two frames never land on one refresh (one of them
// would be dropped). A previous target more than two refreshes ahead is not
// chained to, so delays cannot pile up. Returns 0 without a grid. The caller
// asks for half a refresh before the target so jitter cannot push it late.
inline int64_t vsyncTarget(int64_t desired, int64_t refNs, int64_t periodNs, int64_t lastTarget) {
    if (refNs <= 0 || periodNs <= 0) return 0;
    const int64_t slots = int64_t(std::llround(double(desired - refNs) / double(periodNs)));
    int64_t target = refNs + slots * periodNs;
    if (lastTarget > 0 && target <= lastTarget && lastTarget - desired < 2 * periodNs) target = lastTarget + periodNs;
    return target;
}

// First present time of a batch: continue the display timeline while its next
// slot is still ahead, otherwise start now. Never schedules a catch-up burst.
inline int64_t batchStart(int64_t lastPresentNs, int64_t stepNs, int64_t nowNs) {
    if (lastPresentNs <= 0 || stepNs <= 0) return nowNs;
    const int64_t next = lastPresentNs + stepNs;
    return next < nowNs || next > nowNs + stepNs ? nowNs : next;
}

// When the frames of a pair are shown: each on a display refresh of its own, at
// a constant delay behind the game.
//
// A burst does not work: with swap interval 0 Android keeps one frame waiting
// and replaces it with the next one queued, so of 16 frames queued at once the
// display got the first two or three and the last, whatever times they asked
// for. The caller queues each frame aheadRefreshes() before its refresh.
//
// The delay runs from a real frame's queue time to its refresh. It is the 85th
// percentile of what the last kWindow pairs needed for their first in-between
// frame to be on time, so a game's uneven frame times are not seen as uneven
// motion. A pair that comes later than that is spread over the refreshes it
// has left. One long pause does not raise the delay.
struct Playout {
    static constexpr int kWindow = 32;
    static constexpr int kAheadRefreshes = 3;
    // Android takes in fewer waiting frames on a slow display. Measured on an
    // Adreno 750: three refreshes ahead, 60 Hz showed 31 of 60 frames a second,
    // two ahead all of them; 120 Hz shows all of them at three.
    static constexpr int64_t kSlowRefreshNs = 10000000LL;
    static int aheadRefreshes(int64_t refreshNs) { return refreshNs < kSlowRefreshNs ? kAheadRefreshes : 2; }
    static constexpr int kLeadRefreshes = 2;            // least time from taking a pair in to its first refresh
    static constexpr int64_t kMaxPairNs = 250000000LL;  // longer: a pause, start over
    static constexpr int kLateFirsts = 3;               // late first frames, of the last 32, that raise startNs
    static constexpr int kCalm = 300;
    static constexpr int kMaxCalm = 4800;

    struct Batch {
        int64_t realNs;  // refresh of the real frame, the last of the batch
        int refreshes;   // refreshes from the first in-between frame to it, both included
    };

    int64_t shownNs = 0;  // refresh of the last real frame, 0 = start over
    int64_t delayNs = 0;
    int64_t spacingNs = 0;  // refresh length of the last plan
    // From taking a pair in to its first refresh: the analysis, one in-between
    // frame and the compositor. Starts at three refreshes, rises when first
    // frames reach the display late and falls back after `calm` pairs. Below
    // kAheadRefreshes + 1: the presenter is free for a pair that long before
    // the pair's first refresh.
    int64_t startNs = 0;
    int64_t needed[kWindow] = {};
    int pairs = 0;
    uint32_t lateHistory = 0;
    int clean = 0, calm = kCalm;

    // Generation stopped: the next pair starts a new timeline.
    void restart() {
        shownNs = 0;
        pairs = 0;
    }

    static int64_t refreshAfter(int64_t t, int64_t gridNs, int64_t refreshNs) {
        const int64_t offset = (t - gridNs) % refreshNs;
        return offset == 0 ? t : t + (offset > 0 ? refreshNs - offset : -offset);
    }

    // |readyNs|: when the current frame had finished rendering, |nowNs|: when
    // the pair is taken in. |gridNs| is any past refresh, 0 = none known.
    Batch plan(int64_t prevStampNs, int64_t stampNs, int64_t readyNs, int64_t nowNs, int64_t gridNs,
               int64_t refreshNs) {
        if (startNs == 0) startNs = 3 * refreshNs;
        spacingNs = refreshNs;
        if (gridNs <= 0) gridNs = shownNs > 0 ? shownNs : nowNs;
        // Not |startNs|, which only shapes the delay: a pair taken in a little
        // late would give up a whole refresh, every time.
        const int64_t earliest = refreshAfter(nowNs + kLeadRefreshes * refreshNs, gridNs, refreshNs);
        const int64_t interval = stampNs - prevStampNs;
        if (prevStampNs <= 0 || interval <= 0 || interval > kMaxPairNs) {
            shownNs = earliest;
            return {earliest, 1};
        }
        needed[pairs++ % kWindow] = readyNs + startNs - refreshNs - prevStampNs;
        const int count = std::min(pairs, kWindow);
        int64_t sorted[kWindow];
        std::copy(needed, needed + count, sorted);
        int64_t* wanted = sorted + (count - 1) * 85 / 100;
        std::nth_element(sorted, wanted, sorted + count);
        if (pairs == 1 || shownNs == 0)
            delayNs = *wanted;
        else
            delayNs += std::clamp(*wanted - delayNs, -refreshNs / 4, refreshNs);
        int64_t real = refreshAfter(stampNs + delayNs, gridNs, refreshNs);
        const int64_t first =
            shownNs > 0 && real - shownNs <= kMaxPairNs ? std::max(earliest, shownNs + refreshNs) : earliest;
        real = std::max(real, first);
        shownNs = real;
        return {real, int((real - first + refreshNs / 2) / refreshNs) + 1};
    }

    // Whether a frame queued at |stampNs| comes too late: the refresh plan()
    // would give it has passed, or no in-between frame fits before it although
    // the pair spans several refreshes. A game above half the display's rate has
    // pairs of a single refresh, which need no such room: at 60 Hz an uneven
    // 36 fps game lost frames that were in time, KeepUp left out every second
    // one for it, and the picture was 96 ms behind instead of 71. |periodNs|:
    // the game's; one faster than the display has frames without a refresh.
    bool missed(int64_t stampNs, int64_t nowNs, double periodNs) const {
        if (shownNs == 0 || spacingNs <= 0) return true;
        const int64_t due = refreshAfter(stampNs + delayNs, shownNs, spacingNs);
        const int64_t earliest = refreshAfter(nowNs + kLeadRefreshes * spacingNs, shownNs, spacingNs);
        const int64_t span = due - shownNs;
        if (span < spacingNs / 2 && periodNs < double(spacingNs)) return true;
        return span < spacingNs * 3 / 2 ? earliest > due : earliest >= due;
    }

    // At most as far ahead as frames are queued, and three quarters of a refresh
    // for the work: on a slow display, where frames go two refreshes ahead, one
    // more refresh was only delay (62.5 ms instead of 45.8 at 60 Hz).
    // |ahead|: the most refreshes frames are queued ahead, below aheadRefreshes().
    void startEarlier(int64_t refreshNs, int ahead = kAheadRefreshes) {
        startNs = std::min(startNs + refreshNs / 4,
                           std::min(aheadRefreshes(refreshNs), ahead) * refreshNs + refreshNs * 3 / 4);
        lateHistory = 0;
        clean = 0;
        calm = std::min(calm * 2, kMaxCalm);
    }

    // The first in-between frame of a pair reached the display, on time or not.
    void firstShown(bool late, int64_t refreshNs, int ahead = kAheadRefreshes) {
        lateHistory = (lateHistory << 1) | (late ? 1u : 0u);
        if (__builtin_popcount(lateHistory) >= kLateFirsts) {
            startEarlier(refreshNs, ahead);
        } else if (late) {
            clean = 0;
        } else if (++clean >= calm) {
            startNs = std::max(startNs - refreshNs / 4, 2 * refreshNs);
            clean = 0;
        }
    }
};

// Whether the camera moves, from Gpu::takeStill() of each pair. A guess moves
// the picture on, but hardly an object over a background that stands still: with
// a still camera, showing real frames sooner mostly takes in-between pictures away.
struct CameraMotion {
    // Of the picture's detail, the share that stood still. In recorded games
    // mostly 0.25 to 0.5 in motion (the HUD, the far distance), 0.9 and more
    // with a still camera.
    static constexpr float kMoves = 0.55f, kStands = 0.85f;
    static constexpr int kPairs = 2;  // in a row: a scene cut is one
    static constexpr int64_t kHoldNs = 300000000LL;

    bool moves = false;
    int pairs = 0;
    int64_t movedNs = 0;  // the last pair that did not stand still

    void add(float still, int64_t stampNs) {
        pairs = still < kMoves ? pairs + 1 : 0;
        if (pairs >= kPairs) moves = true;
        if (still <= kStands) movedNs = stampNs;
    }
    bool at(int64_t stampNs) {
        if (stampNs - movedNs >= kHoldNs) moves = false;
        return moves;
    }
};

// Guessing ahead: a pair's pictures are shown |refreshes| sooner than Playout
// plans them, the newest game frame too. What is left of the batch gets pictures
// guessed past that frame, moved on along the pair's motion, and the next pair
// goes on from there. At most half the game's frame period: the further ahead,
// the more a guess is off when the motion changes.
struct Lead {
    // Of the game's frame period: half, and a little for a game just above a
    // rate that allows it (kCapSlack).
    static constexpr double kMost = 0.55;
    static constexpr double kHysteresis = 0.06;  // of a refresh
    int most = 0;                                // what the game's rate allows
    int refreshes = 0;                           // of the last pair
    int before = 0;                              // of the pair before it

    // For a pair over |spread| refreshes; one of them is the real frame's.
    // |moves|: see CameraMotion.
    void plan(bool on, bool moves, double periodNs, int64_t refreshNs, int spread) {
        const double fits = on && refreshNs > 0 ? kMost * periodNs / double(refreshNs) : 0.0;
        if (fits < double(most) - kHysteresis || fits >= double(most + 1) + kHysteresis) most = int(fits);
        before = refreshes;
        refreshes = moves ? std::min(most, spread - 1) : 0;
    }
};

// The |shown| frames of a pair, evenly on its |spread| refreshes.
struct Slots {
    int spread, shown, ahead;
    float beat;       // a refresh, in the time between the pair's two game frames
    float start;      // how much of that time the pair before has shown
    int skipped = 0;  // frames of the even spacing that fell to the pair before

    Slots(int spread, int shown, const Lead& lead, int64_t refreshNs, int64_t pairNs)
        : spread(spread),
          shown(shown),
          ahead(lead.refreshes),
          beat(pairNs > 0 ? float(double(refreshNs) / double(pairNs)) : 0.f),
          start(std::min(1.f, float(lead.before) * beat)) {
        while (even(skipped + 1) <= ahead) ++skipped;
    }
    int even(int index) const { return (index * spread + shown / 2) / shown; }
    // Of frame |frame|, from 1 to |shown|: its refresh, from 1 to |spread|.
    int refresh(int frame) const { return even(skipped + frame) - ahead; }
    bool real(int frame) const { return skipped + frame == shown; }
    // The moment it shows, |offset| refreshes from its own: 0 the pair's first
    // game frame, 1 the second. Past that one time goes on as on the display,
    // never further than the pair's own motion once more.
    float phase(int frame, float offset = 0.f) const {
        const float at = float(refresh(frame)) + offset, newest = float(spread - ahead);
        return at <= newest ? start + (1.f - start) * (at * (1.f / newest)) : std::min(1.f + (at - newest) * beat, 2.f);
    }
    // Its place for Extras, which counts the real frame last.
    int place(int frame) const { return real(frame) ? shown : skipped + frame > shown ? frame - 1 : frame; }
};

// Android shows queued frames in order, one a refresh. With a frame for every
// refresh, one that comes late pushes all after it a refresh back, for good:
// the picture is a refresh later than planned, and every pair's first frame
// looks late, which raised Playout::startNs to its maximum too. One in-between
// frame left out lets the queue catch up. When it falls back again soon, the
// wait before the next one doubles, so the picture does not skip all the time,
// and the pairs' first frames start earlier.
struct Backlog {
    static constexpr int kPushed = 8;  // frames in a row pushed back
    static constexpr int64_t kWaitNs = 1000000000LL, kMaxWaitNs = 32000000000LL;
    static constexpr int64_t kCalmNs = 10000000000LL;  // this long after a skip it did not fail

    int64_t lastNs = 0, skippedNs = 0, waitNs = kWaitNs;  // refreshes asked for
    bool late = false;
    int pushed = 0;
    bool again = false;  // the last skip came soon after the one before

    // A frame reached the display. True: it was late only because the one
    // before it was.
    bool shown(int64_t targetNs, bool lateNow, int64_t refreshNs) {
        const bool chained = lateNow && late && targetNs - lastNs < refreshNs * 3 / 2;
        lastNs = targetNs;
        late = lateNow;
        if (targetNs > skippedNs) pushed = chained ? pushed + 1 : 0;
        return chained;
    }
    // Whether to leave out the in-between frame for |targetNs|.
    bool skip(int64_t targetNs) {
        if (pushed < kPushed || (skippedNs > 0 && targetNs - skippedNs < waitNs)) return false;
        again = skippedNs > 0 && targetNs - skippedNs < std::max(kCalmNs, 2 * waitNs);
        waitNs = again ? std::min(2 * waitNs, kMaxWaitNs) : kWaitNs;
        skippedNs = targetNs;
        pushed = 0;
        return true;
    }
};

// A game well above the display's rate leaves nothing to generate: its frames
// are shown as they are, one a refresh; with Force, which ignores the display's
// rate, only above kForcedNs a frame. Drawing every one of
// them took the GPU from the game: the black hole scene ran at 1000 fps instead
// of 1800.
struct RealOnly {
    static constexpr double kEnter = 0.6, kLeave = 0.75;  // of a refresh, the game's frame period
    static constexpr double kForcedNs = 4e6;              // the longest period that counts with Force
    static constexpr double kApart = 0.75;                // of a refresh, between two frames taken in
    bool on = false;
    int64_t shownNs = 0;  // refresh of the last frame

    bool update(double periodNs, int64_t refreshNs, bool force = false) {
        on =
            periodNs > 0.0 && periodNs < (on ? kLeave : kEnter) * double(refreshNs) && (!force || periodNs < kForcedNs);
        if (!on) shownNs = 0;
        return on;
    }
    // The refresh for a frame drawn now.
    int64_t next(int64_t nowNs, int64_t gridNs, int64_t refreshNs) {
        const int64_t from = std::max(nowNs, shownNs) + refreshNs / 2;
        return shownNs = Playout::refreshAfter(from, gridNs > 0 ? gridNs : nowNs, refreshNs);
    }
};

// Who searches for the motion. The CPU's search (cpu_motion.h) leaves the GPU to
// the game, but has to be done by the time a pair's in-between frames are due.
// Where it often is not, on slow cores or for a very fast game, the GPU searches
// for a while. A game with more busy threads than the phone has cores makes 10%
// of the pairs late, up to eight in a row: over 32 pairs that looked like a CPU
// too slow for it.
struct CpuSearch {
    static constexpr double kMost = 0.3, kWeight = 1.0 / 128;         // late pairs, as a share of all
    static constexpr int kRest = 300, kMaxRest = 4800, kCalm = 2000;  // pairs
    double late = 0.0;
    int resting = 0, rest = kRest, calm = 0;

    bool use() const { return resting == 0; }
    // Once a pair. |inTime|: of one the CPU searched.
    void pair(bool onCpu, bool inTime) {
        if (!onCpu) {
            if (resting > 0) --resting;
            return;
        }
        late += ((inTime ? 0.0 : 1.0) - late) * kWeight;
        if (late > kMost) {
            resting = rest;
            rest = std::min(rest * 2, kMaxRest);
            late = 0.0;
            calm = 0;
        } else if (++calm == kCalm) {
            rest = kRest;
        }
    }
};

// The rate the display really runs at. Android may run it below its fastest
// mode, or below the rate asked for: at 120 frames a second on 60 Hz half the
// frames were never shown.
struct DisplayRate {
    static constexpr int64_t kCheckNs = 100000000LL;
    static constexpr double kSlower = 1.1;

    int64_t checkedNs = 0;
    int64_t refreshNs = 0, seenNs = 0;  // 0 = not known

    bool due(int64_t nowNs) {
        if (checkedNs > 0 && nowNs - checkedNs < kCheckNs) return false;
        checkedNs = nowNs;
        return true;
    }
    static bool same(int64_t a, int64_t b) { return std::llabs(a - b) * 20 <= std::max(a, b); }
    // A rate counts once two checks in a row found it. True: it changed.
    bool found(int64_t intervalNs) {
        const bool twice = intervalNs > 0 && same(intervalNs, seenNs);
        seenNs = intervalNs;
        if (!twice || same(intervalNs, refreshNs)) return false;
        refreshNs = intervalNs;
        return true;
    }
    // |hz|: the rate asked for, which stays the limit.
    float limit(float hz) const {
        return refreshNs > 0 && double(refreshNs) > kSlower * 1e9 / double(hz) ? float(1e9 / double(refreshNs)) : hz;
    }
};

// Smoothed real-frame period from consecutive queue timestamps. Gaps longer
// than maxNs (pauses, loading) are ignored.
inline double updatePeriod(double periodNs, int64_t previousNs, int64_t currentNs, int64_t maxNs) {
    if (previousNs <= 0 || currentNs <= previousNs || currentNs - previousNs > maxNs) return periodNs;
    const double delta = double(currentNs - previousNs);
    return periodNs > 0.0 ? periodNs + 0.25 * (delta - periodNs) : delta;
}

}  // namespace framegen
