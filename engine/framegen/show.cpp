// Showing a real frame and the in-between frames before it on the display timeline.
#include "presenter_util.h"

namespace framegen {

// The frame taken in and the in-between frames before it.
void Session::showNext() {
    int64_t stamp = next_.stamp;
    const int64_t readyNs = next_.readyNs;
    const RealSource source{next_.stamp, next_.takenNs};
    next_ = {};
    gpu_.advance();
    if (surfaceLost_) return;
    const int width = frameWidth_, height = frameHeight_;
    if (outputScale_.load() != sizedScale_) sizeWindow(width, height);

    // Pacing. The real-frame period comes from the frames' queue times; the
    // in-between frames are spread over it.
    const int64_t planStart = nowNs();
    const Pacing settings = pacing();
    const int64_t now = nowNs();
    if (stamp <= 0 || std::llabs(stamp - now) > 1000000000LL) stamp = now;
    const int64_t prevStamp = lastStamp_;
    period_ = updatePeriod(period_, lastStamp_, stamp, kMaxSourcePeriodNs);
    lastStamp_ = stamp;
    // The game's own rate, while it is presenting: the batch fits between
    // its frames, so the presenter is ready for the next one.
    const int64_t gamePeriod = gamePeriodNs_.load();
    if (gamePeriod > 0 && now - gameQueuedAt_.load() < kMaxSourcePeriodNs) period_ = double(gamePeriod);
    const PhasePlan plan = planPhases(settings.multiplier, period_, settings.sourceCapNs, gpu_.hasPair());
    const bool force = settings.force;
    int phases = plan.phases;
    // Generated cap: the in-between frames stay within it, whatever the game's
    // own rate. More frames than the display has refreshes are drawn only with
    // Force or for a cap above its rate.
    const float displayHz = this->displayHz(settings);
    const int64_t refresh = int64_t(1e9 / double(displayHz));
    int capPhases = 0;
    if (phases > 1) {
        capPhases = generatedCap_.phases(settings.generatedCapFps, period_);
        if (capPhases > 0) phases = std::min(phases, capPhases);
        displayPhases_ = std::max(framegen::capPhases(displayPhases_, displayHz, period_),
                                  period_ > (displayPhases_ > 1 ? 1.15 : 1.25) * double(refresh) ? 2 : 1);
    }
    const bool beyond =
        force || settings.generatedCapFps <= 0.f || settings.generatedCapFps > std::max(displayHz, kDefaultCapFps);
    const int allowed = beyond ? plan.phases : std::min(plan.phases, displayPhases_);
    phases = std::min(phases, allowed);
    const bool realOnly = realOnly_.update(period_, refresh, force);
    if (realOnly) phases = 1;
    // A newly chosen mode starts Game first over: a new baseline of the
    // game's own rate.
    if (settings.mode != lastMode_) {
        lastMode_ = settings.mode;
        gameFirst_.reset();
    }
    // Force generation skips Game first and the load guard: the game may slow
    // down for in-between frames.
    const bool gameFirst = settings.mode == kModeGameFirst && !force;
    if (phases > 1 && gameFirst) {
        // Game first watches the game's rate against its own baseline and
        // takes the load guard's place.
        const int wanted = phases, before = gameFirst_.step, probes = gameFirst_.probes;
        const GameFirst::Plan firstPlan = gameFirst_.update(wanted, period_);
        phases = firstPlan.phases;
        if (phases <= 1) ++framesProbed_;
        if (gameFirst_.probes != probes)
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "Game first: the game runs at %.1f fps without frame generation",
                         gameFirst_.baseline > 0.0 ? 1e9 / gameFirst_.baseline : 0.0);
        if (gameFirst_.step != before) {
            const GameFirst::Plan now = GameFirst::planFor(gameFirst_.step, wanted);
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "Game first: game at %.1f fps (%.1f without generation), now x%d",
                         1e9 / period_, gameFirst_.baseline > 0.0 ? 1e9 / gameFirst_.baseline : 0.0, now.phases);
        }
    } else if (phases > 1 && !force) {
        const int wanted = phases, trips = loadGuard_.trips;
        phases = loadGuard_.update(phases, period_);
        if (loadGuard_.trips != trips)
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "x%d slowed the game to %.1f fps: x%d for %d real frames", wanted,
                         1e9 / period_, phases, loadGuard_.held);
    }
    // Behind the game there are only pairs too far apart to interpolate, shown
    // late.
    const uint64_t queued = queued_.load();
    const int lost = int(int64_t(queued - keepUpQueued_)) - 1 - leftOut_;
    keepUpQueued_ = queued;
    leftOut_ = 0;
    apartNs_ = realOnly ? int64_t(RealOnly::kApart * double(refresh)) : 0;
    int stride = 1, extra = 0;
    if (phases > 1) {
        const int level = keepUp_.level, each = std::min(phases, displayPhases_);
        // Pairs with fewer refreshes than most need extra frames too, or Force
        // would stay at the display's rate.
        const int refreshes = std::max(1, int(period_ / double(refresh) + 0.05));
        const int highest = !beyond ? 0 : force ? std::max(1, Extras::needed(phases, refreshes)) : KeepUp::kMostExtra;
        const bool more = force || phases > displayPhases_;
        const bool startOver = prevStamp > 0 && keepUp_.update(lost, each, period_, highest, force, more);
        const KeepUp::Plan keep = keepUp_.plan(each, highest, force, more);
        if (keepUp_.level != level)
            FRAMEGEN_LOG(ANDROID_LOG_INFO,
                         "Keep up: level %d, %d frames per game frame, 1 of %d game frames, %d extra a refresh%s",
                         keepUp_.level, keep.phases, keep.stride, keep.extra,
                         keep.generate ? "" : ", real frames only");
        stride = keep.stride;
        extra = keep.extra;
        if (stride > 1) apartNs_ = int64_t((double(stride) - 0.5) * period_);
        phases = startOver || !keep.generate ? 1 : keep.phases < each ? keep.phases : phases * stride;
    }
    if (plan.phases > 1 && phases < std::min(allowed, capPhases > 0 ? capPhases : allowed)) {
        if (gameFirst)
            ++framesGuardCut_;
        else
            ++framesBudgetCut_;
    }
    pollVsync();
    planStat_.add(double(nowNs() - planStart) / 1e6);

    EGLint outputWidth = 0, outputHeight = 0;
    eglQuerySurface(display_, surface_, EGL_WIDTH, &outputWidth);
    eglQuerySurface(display_, surface_, EGL_HEIGHT, &outputHeight);
    if (!gpu_.setUpscale(upscaling_ ? int(sizedScale_ & 0xff) : 0, width, height)) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "Upscaling unavailable; using system scaling");
        upscaleFailed_ = true;
        sizeWindow(width, height);
    }
    // Upscaled when it is presented.
    if (upscaling_ || outputWidth <= 0 || outputHeight <= 0) {
        outputWidth = width;
        outputHeight = height;
    }
    drawWidth_ = outputWidth;
    drawHeight_ = outputHeight;
    guessedNs_ = 0;
    searchAhead_ = false;

    const bool crossFade = period_ > 0.0 && period_ < kCrossFadePeriodNs;
    if (phases <= 1) {
        gpu_.dropSearch();
        timer_.begin(GpuTimer::Current);
        const int64_t submitStart = nowNs();
        gpu_.drawCurrent(outputWidth, outputHeight);
        submitNs_ += nowNs() - submitStart;
        timer_.end();
        realSource_ = source;
        if (realOnly) {
            const int64_t target = realOnly_.next(nowNs(), vsyncRef_, refresh);
            present(target, refresh);
            waitUntil(target - refresh);
        } else {
            present(0);
        }
        playout_.restart();
        lead_ = Lead{};
        ++phaseHistogram_[1];
        return;
    }
    if (crossFade) ++framesCrossFaded_;
    gpu_.setCpuSearch(cpuSearch_.use());
    const int most = generatedCap_.earn(prevStamp > 0 ? stamp - prevStamp : 0, period_);
    const bool generates = most > 0;  // else shown alone, at its place in the same timeline
    framesCapped_ += !generates;
    const bool onCpu = generates && !crossFade && gpu_.canSearch();
    const auto analyze = [&] {
        timer_.begin(GpuTimer::Analyze);
        const int64_t submitStart = nowNs();
        gpu_.analyze(settings.ahead);
        submitNs_ += nowNs() - submitStart;
        timer_.end();
        if (onCpu) searchStat_.add(gpu_.searchMs());
    };
    bool found = crossFade;  // the pair's motion
    if (onCpu) {
        startSearch();
        if (gpu_.searched()) {
            analyze();
            found = true;
        }
    } else if (generates && !crossFade) {
        gpu_.dropSearch();
        analyze();
        glFlush();  // the GPU starts while this thread waits for the first refresh
        found = true;
    }
    if (!crossFade) {
        for (float still; (still = gpu_.takeStill()) >= 0.f;) cameraMotion_.add(still, stamp);
    }
    const Playout::Batch batch = playout_.plan(prevStamp, stamp, readyNs, now, vsyncRef_, refresh);
    // Limited by the display alone, every refresh gets a frame, however many
    // this pair spans.
    const bool everyRefresh = phases >= displayPhases_ * stride;
    const int shown = std::min({everyRefresh ? batch.refreshes : phases, batch.refreshes, most + 1});
    ++phaseHistogram_[std::min(shown, 16)];
    const bool merges = everyRefresh && generatedCap_.fills(displayPhases_);
    const Extras extras = Extras::plan(merges ? std::min(phases, most + 1) - shown : 0, shown, extra);
    // Read while this pair is shown, as the next game frame comes in.
    searchAhead_ = !crossFade && generatedCap_.nextPair(shown - 1 + extras.count);
    lead_.plan(settings.ahead && !crossFade && generates, cameraMotion_.at(stamp), period_, refresh, batch.refreshes);
    ++pairs_;
    pairsGuessed_ += lead_.refreshes > 0;
    leadNs_ += lead_.refreshes * refresh;
    const Slots slots(batch.refreshes, shown, lead_, refresh, stamp - prevStamp);
    const bool filled = shown == 1 && Extras::fills(period_, refresh);
    for (int frame = 1; frame <= shown; ++frame) {
        const bool real = slots.real(frame);
        const int64_t target = batch.realNs - (batch.refreshes - slots.refresh(frame)) * refresh;
        if (!waitUntil(target - std::min(Playout::aheadRefreshes(refresh), aheadMost_) * refresh)) return;
        // Merged frames lie evenly around their refresh's time, so its picture
        // does not move; otherwise the last one drawn is the one shown. Alone on
        // its refresh, the real frame has the extra ones drawn before it.
        int parts = extras.frames(slots.place(frame), shown);
        if ((!real || parts > 1) && !found) {
            if (!waitUntil(target - refresh, true)) return;
            if (gpu_.searched()) {
                analyze();
                found = true;
            }
        }
        // Too late for its refresh: it would only replace the next one.
        if (!real && (!found || nowNs() > target - refresh)) {
            if (frame == 1) playout_.firstShown(true, refresh, aheadMost_);
            continue;
        }
        if (!real && backlog_.skip(target)) {
            ++framesCaughtUp_;
            if (backlog_.again) playout_.startEarlier(refresh, aheadMost_);
            continue;
        }
        if (!found) parts = 1;
        const int64_t submitStart = nowNs();
        for (int part = 1; part <= parts; ++part) {
            const float offset = settings.shutter > 0.f ? Extras::mergeOffset(part, parts, settings.shutter, filled)
                                                        : float(part - parts) / float(parts);
            const bool newest = real && part == parts;
            const float t = real ? std::min(slots.phase(frame, offset), 1.f) : slots.phase(frame, offset);
            timer_.begin(newest ? GpuTimer::Current : GpuTimer::Phase);
            gpu_.setWeight(settings.shutter > 0.f ? 1.f / float(part) : 1.f);
            if (newest)
                gpu_.drawCurrent(outputWidth, outputHeight);
            else if (crossFade)
                gpu_.drawMix(std::min(t, 1.f), outputWidth, outputHeight);
            else
                gpu_.drawPhase(t, outputWidth, outputHeight);
            timer_.end();
            // The screen shows the last frame of a refresh only; the recorder
            // takes each of them, at its own time. Blended live, the frames are
            // averaged into the window and only the result can be taken.
            if (part < parts && settings.shutter <= 0.f)
                record(target + int64_t(double(offset) * double(refresh)), outputWidth, outputHeight);
        }
        gpu_.setWeight(1.f);
        submitNs_ += nowNs() - submitStart;
        if (real) realSource_ = source;
        if (!present(target, refresh, frame == 1)) return;
        pollVsync();
        guessedNs_ = !real && slots.phase(frame) > 1.f ? target : 0;
        const int made = real ? parts - 1 : parts;
        framesGenerated_ += made;
        generatedCap_.spend(made);
        for (int part = 0; part < made; ++part) notifyGenerated();
    }
    if (!found) gpu_.dropSearch();
    if (shown + extras.count <= 1 || crossFade) return;
    const bool usedCpu = cpuSearch_.use();
    cpuSearch_.pair(onCpu, found);
    if (cpuSearch_.use() != usedCpu)
        FRAMEGEN_LOG(
            ANDROID_LOG_INFO,
            usedCpu ? "Motion search: too slow on the CPU, on the GPU for %d pairs" : "Motion search: on the CPU again",
            cpuSearch_.resting);
    if (!onCpu) return;
    ++(found ? pairsSearched_ : pairsUnsearched_);
}

void Session::settle() {
    if (guessedNs_ == 0 || surfaceLost_ || nowNs() - guessedNs_ < Playout::kMaxPairNs) return;
    guessedNs_ = 0;
    gpu_.drawCurrent(drawWidth_, drawHeight_);
    present(0);
}

}  // namespace framegen
