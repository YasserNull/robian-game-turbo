// Presenter thread of frame generation. It owns the game's real window:
// takes each frame the game queued to the AImageReader, copies it, releases
// it at once (the game never waits on interpolation work), and presents the
// in-between frames followed by the real frame on the display timeline.
// This file: starting and stopping the session, and its loop.
#include "presenter_util.h"

namespace framegen {

Session::Session(ANativeWindow* window, int width, int height, int readerImages)
    : window_(window), width_(width), height_(height), readerImages_(readerImages) {
    ANativeWindow_acquire(window_);
}

void Session::setOutputScale(const OutputScale& scale) {
    const bool valid = scale.mode > 0 && scale.mode < 256 && scale.width > 0 && scale.width < 65536 &&
                       scale.height > 0 && scale.height < 65536;
    outputScale_ = valid ? uint64_t(scale.mode) | uint64_t(scale.width) << 8 | uint64_t(scale.height) << 24 : 0;
}

Session::~Session() { stop(); }

bool Session::start() {
    const Ndk& api = ndk();
    if (readerImages_ < kReaderImages || readerImages_ > kMaxReaderImages) readerImages_ = kReaderImages;
    wakeFd_ = eventfd(0, EFD_NONBLOCK | EFD_CLOEXEC);
    if (wakeFd_ < 0) return false;
    if (api.readerNew(width_, height_, kFormatPrivate, kUsageSampled | kUsageColorOutput, readerImages_, &reader_) !=
            0 ||
        !reader_) {
        reader_ = nullptr;
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "AImageReader %dx%d unavailable", width_, height_);
        return false;
    }
    if (api.readerWindow(reader_, &readerWindow_) != 0 || !readerWindow_) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "AImageReader window unavailable");
        stop();
        return false;
    }
    listener_.context = this;
    listener_.onImageAvailable = &Session::onImage;
    if (api.readerListener(reader_, &listener_) != 0) {
        FRAMEGEN_LOG(ANDROID_LOG_WARN, "AImageReader listener rejected");
        stop();
        return false;
    }
    thread_ = std::thread(&Session::run, this);
    std::unique_lock<std::mutex> lock(mutex_);
    const bool settled = started_.wait_for(lock, kStartWait, [&] { return state_ != State::Starting; });
    const bool running = settled && state_ == State::Running;
    lock.unlock();
    if (!running) {
        stop();
        return false;
    }
    FRAMEGEN_LOG(ANDROID_LOG_INFO, "Session %dx%d started, %d reader images", width_, height_, readerImages_);
    return true;
}

void Session::stop() {
    stopping_ = true;
    wake();
    if (thread_.joinable()) thread_.join();
    if (reader_) {
        ndk().readerListener(reader_, nullptr);
        ndk().readerDelete(reader_);  // also frees readerWindow_
        reader_ = nullptr;
        readerWindow_ = nullptr;
    }
    if (wakeFd_ >= 0) close(wakeFd_);
    wakeFd_ = -1;
    if (window_) {
        ANativeWindow_release(window_);
        window_ = nullptr;
    }
}

void Session::wake() {
    const uint64_t one = 1;
    if (wakeFd_ >= 0) (void)!write(wakeFd_, &one, sizeof(one));
}

// Reader thread. With no hook in the game (countArrivals) a frame counts when it arrives here.
void Session::onImage(void* context, AImageReader*) {
    auto* session = static_cast<Session*>(context);
    if (session->countsArrivals_.load()) {
        session->queued();
        if (auto arrived = session->onArrival_.load()) arrived();
    }
    session->wake();
}

void Session::countArrivals(void (*onArrival)()) {
    onArrival_.store(onArrival);
    countsArrivals_.store(true);
}

// Game thread, after its present returned. Never waits: the game runs at its
// own rate and the presenter takes the newest frame, skipping any it could
// not keep up with.
void Session::queued() {
    queued_.fetch_add(1);
    const int64_t now = nowNs();
    const int64_t previous = gameQueuedAt_.exchange(now);
    const double period = updatePeriod(double(gamePeriodNs_.load()), previous, now, kMaxSourcePeriodNs);
    gamePeriodNs_.store(int64_t(period));
    if (previous > 0 && now - previous < 1000000000LL) {
        const int64_t gap = now - previous;
        gameGapSumNs_.fetch_add(gap);
        gameGapCount_.fetch_add(1);
        int64_t seen = gameGapMaxNs_.load();
        while (gap > seen && !gameGapMaxNs_.compare_exchange_weak(seen, gap)) {}
    }
}

void Session::gameWaits(int64_t acquireNs, int64_t presentNs) {
    const int64_t now = nowNs();
    const int64_t last = gameLastNs_.exchange(now);
    if (last > 0 && now - last < 1000000000LL) gameIntervalNs_.fetch_add(now - last);
    gameAcquireNs_.fetch_add(acquireNs);
    gamePresentNs_.fetch_add(presentNs);
    gameFrames_.fetch_add(1);
}

void Session::run() {
    markPresenterThread();
    pthread_setname_np(pthread_self(), "FrameGen");
    setpriority(PRIO_PROCESS, 0, -4);
    gpu_.onSearched([this] { wake(); });
    const bool ready = setupEgl() && gpu_.init(compute_);
    if (ready) timer_.init();
    {
        std::lock_guard<std::mutex> lock(mutex_);
        state_ = ready ? State::Running : State::Failed;
    }
    started_.notify_all();
    if (!ready) {
        teardownEgl();
        return;
    }
    FRAMEGEN_LOG(ANDROID_LOG_INFO, "Presenter ready: GLES %s, interpolation %s, fences %s, timed present %s",
                 compute_ ? "3.1" : "3.0", gpu_.interpolationAvailable() ? "on" : "off",
                 nativeFence_ ? "native" : "cpu", presentationTime_ ? "on" : "off");
    reportAt_ = nowNs() + 5000000000LL;
    while (!stopping_) {
        const int64_t start = nowNs();
        hintFrameRate();
        takeQueued();
        takeNext(false);
        if (!next_.taken) {
            settle();
            const bool rendering = !inflight_.empty();
            const int64_t restStart = nowNs();
            rest(restStart + kIdleWaitNs);
            if (rendering) fenceNs_ += nowNs() - restStart;
            waitedNs_ = 0;
            continue;
        }
        if (next_.stamp > 0 && next_.readyNs > next_.stamp && next_.readyNs - next_.stamp < 1000000000LL)
            readyStat_.add(double(next_.readyNs - next_.stamp) / 1e6);
        showNext();
        submitStat_.add(double(submitNs_) / 1e6);
        const int64_t now = nowNs(), busy = now - start - waitedNs_;
        submitNs_ = waitedNs_ = 0;
        busyNs_ += busy;
        busyStat_.add(double(busy) / 1e6);
        if (lastProcessStartNs_ > 0) gapStat_.add(double(start - lastProcessStartNs_) / 1e6);
        lastProcessStartNs_ = start;
        if (now >= reportAt_) {
            const double seconds = double(now - reportAt_ + 5000000000LL) / 1e9;
            const Pacing current = pacing();
            FRAMEGEN_LOG(
                ANDROID_LOG_INFO,
                "real %.1f fps, generated %.1f fps, skipped %.1f fps, x%d%s%s (keep up level %d, generated cap %s, pairs with none left %.1f fps), "
                "display %.0f Hz",
                framesIn_ / seconds, framesGenerated_ / seconds, framesSkipped_ / seconds, current.multiplier,
                current.force ? " forced" : "",
                current.ahead
                    ? (" guessing ahead in " + std::to_string(pairs_ ? 100 * pairsGuessed_ / pairs_ : 0) + "% of pairs")
                          .c_str()
                    : "",
                keepUp_.level,
                current.generatedCapFps > 0.f ? std::to_string(int(current.generatedCapFps)).c_str() : "off",
                framesCapped_ / seconds, displayRate_.limit(current.displayHz > 0.f ? current.displayHz : 60.f));
            FRAMEGEN_LOG(
                ANDROID_LOG_INFO,
                "playout: shown on their refresh %.1f/s, late %.1f/s, never shown %.1f/s, left out to catch up %.1f/s; "
                "%.1f ms behind the game, first frame %.1f ms after its pair, game frames drawn %.1f ms after their present",
                framesOnTime_ / seconds, framesLate_ / seconds, framesLost_ / seconds, framesCaughtUp_ / seconds,
                double(playout_.delayNs - (pairs_ ? leadNs_ / int64_t(pairs_) : 0)) / 1e6,
                double(playout_.startNs) / 1e6, readyStat_.mean());
            pairs_ = pairsGuessed_ = 0;
            leadNs_ = 0;
            readyStat_.clear();
            if (pathStat_.count > 0)
                FRAMEGEN_LOG(ANDROID_LOG_INFO,
                             "path ms mean/max: queued to taken in %.1f/%.1f, taken in to present %.1f/%.1f, present to "
                             "display %.1f/%.1f, queued to display %.1f/%.1f, %llu real frames",
                             inStat_.mean(), inStat_.max, holdStat_.mean(), holdStat_.max, showStat_.mean(),
                             showStat_.max, pathStat_.mean(), pathStat_.max, (unsigned long long)pathStat_.count);
            inStat_.clear();
            holdStat_.clear();
            showStat_.clear();
            pathStat_.clear();
            framesOnTime_ = framesLate_ = framesLost_ = framesCaughtUp_ = 0;
            const uint64_t queuedNow = queued_.load();
            const double presents = double(framesIn_ + framesGenerated_);
            FRAMEGEN_LOG(
                ANDROID_LOG_INFO,
                "rates: game queues %.1f fps, presenter takes %.1f fps, output %.1f fps, cross-fade %.0f%% of real frames, "
                "swap %.2f ms per present, presenter busy %.0f%%",
                double(queuedNow - lastQueued_) / seconds, framesIn_ / seconds, presents / seconds,
                framesIn_ > 0 ? 100.0 * double(framesCrossFaded_) / double(framesIn_) : 0.0,
                presents > 0 ? double(swapNs_) / 1e6 / presents : 0.0, 100.0 * double(busyNs_) / (seconds * 1e9));
            const int64_t gapCount = gameGapCount_.exchange(0);
            const int64_t gapSum = gameGapSumNs_.exchange(0), gapMax = gameGapMaxNs_.exchange(0);
            const uint64_t queuedDelta = queuedNow - lastQueued_;
            const uint64_t unseen =
                queuedDelta > framesIn_ + framesSkipped_ ? queuedDelta - framesIn_ - framesSkipped_ : 0;
            FRAMEGEN_LOG(ANDROID_LOG_INFO,
                         "deep: game gap mean %.2f max %.2f ms; frames replaced in the queue %.1f/s; presenter frame "
                         "mean %.2f max %.2f ms, gap between frames mean %.2f max %.2f ms; swap mean %.2f max %.2f ms; "
                         "phases cut by budget %.1f/s by Game first %.1f/s by cap %.1f/s",
                         gapCount > 0 ? double(gapSum) / double(gapCount) / 1e6 : 0.0, double(gapMax) / 1e6,
                         double(unseen) / seconds, busyStat_.mean(), busyStat_.max, gapStat_.mean(), gapStat_.max,
                         swapStat_.mean(), swapStat_.max, framesBudgetCut_ / seconds, framesGuardCut_ / seconds,
                         framesCapped_ / seconds);
            std::string histogram;
            for (int phases = 1; phases <= 16; ++phases) {
                if (phaseHistogram_[phases] == 0) continue;
                char entry[48];
                std::snprintf(entry, sizeof(entry), " x%d%s:%.0f%%", phases, phases == 16 ? "+" : "",
                              framesIn_ > 0 ? 100.0 * double(phaseHistogram_[phases]) / double(framesIn_) : 0.0);
                histogram += entry;
            }
            FRAMEGEN_LOG(ANDROID_LOG_INFO, "deep: phases shown per real frame:%s", histogram.c_str());
            FRAMEGEN_LOG(ANDROID_LOG_INFO,
                         "cpu ms mean/max: import %.3f/%.3f, pacing %.3f/%.3f, GL submit %.3f/%.3f per real frame, "
                         "output effect %.3f/%.3f per present",
                         importStat_.mean(), importStat_.max, planStat_.mean(), planStat_.max, submitStat_.mean(),
                         submitStat_.max, effectStat_.mean(), effectStat_.max);
            if (pairsSearched_ + pairsUnsearched_ > 0)
                FRAMEGEN_LOG(ANDROID_LOG_INFO,
                             "motion searched on the CPU: %.1f pairs/s, %.1f/s not in time, %.1f ms each, %.1f at most",
                             pairsSearched_ / seconds, pairsUnsearched_ / seconds, searchStat_.mean(), searchStat_.max);
            pairsSearched_ = pairsUnsearched_ = 0;
            searchStat_.clear();
            importStat_.clear();
            planStat_.clear();
            submitStat_.clear();
            effectStat_.clear();
            busyStat_.clear();
            swapStat_.clear();
            gapStat_.clear();
            std::fill(std::begin(phaseHistogram_), std::end(phaseHistogram_), 0);
            framesBudgetCut_ = framesGuardCut_ = 0;
            lastQueued_ = queuedNow;
            framesCrossFaded_ = 0;
            double gpu[GpuTimer::kStages];
            timer_.take(gpu);
            const int64_t gameFrames = gameFrames_.exchange(0);
            const double perGame = gameFrames > 0 ? 1e6 * double(gameFrames) : 0.0;
            const double perReal = framesIn_ > 0 ? 1e6 * double(framesIn_) : 0.0;
            FRAMEGEN_LOG(
                ANDROID_LOG_INFO,
                "timing ms: game frame %.1f, game waits acquire %.1f present %.1f; presenter busy %.1f "
                "(swaps %.1f, game frame done %.1f) per real frame; GPU ingest %.2f analyze %.2f per generated %.2f "
                "real blit %.2f",
                perGame > 0 ? double(gameIntervalNs_.exchange(0)) / perGame : 0.0,
                perGame > 0 ? double(gameAcquireNs_.exchange(0)) / perGame : 0.0,
                perGame > 0 ? double(gamePresentNs_.exchange(0)) / perGame : 0.0,
                perReal > 0 ? double(busyNs_) / perReal : 0.0, perReal > 0 ? double(swapNs_) / perReal : 0.0,
                perReal > 0 ? double(fenceNs_) / perReal : 0.0, gpu[GpuTimer::Ingest], gpu[GpuTimer::Analyze],
                gpu[GpuTimer::Phase], gpu[GpuTimer::Current]);
            if (current.mode == kModeGameFirst && !current.force) {
                const GameFirst::Plan level = GameFirst::planFor(gameFirst_.step, current.multiplier);
                FRAMEGEN_LOG(ANDROID_LOG_INFO,
                             "mode Game first: baseline %.1f fps, now up to x%d, steps down %d up %d, "
                             "real frames measuring %.1f/s",
                             gameFirst_.baseline > 0.0 ? 1e9 / gameFirst_.baseline : 0.0, level.phases,
                             gameFirst_.stepsDown, gameFirst_.stepsUp, framesProbed_ / seconds);
            }
            if (robian::scene_capture::enabled()) {
                const robian::scene_capture::Stats scenes = robian::scene_capture::takeStats();
                FRAMEGEN_LOG(
                    ANDROID_LOG_INFO,
                    "scene: captured %.1f of %.1f presents/s, matched to %.1f of %.1f frames/s, used for %.1f, no buffer free %.1f/s, recorded apart %.1f/s; %s",
                    double(scenes.captured) / seconds, double(scenes.presented) / seconds,
                    double(scenesTaken_) / seconds, framesIn_ / seconds, double(scenesUsed_) / seconds,
                    double(scenes.noSlot) / seconds, double(scenes.apart) / seconds,
                    sceneText_.empty() ? "nothing seen yet" : sceneText_.c_str());
                scenesTaken_ = scenesUsed_ = 0;
                sceneText_.clear();
            }
            // A window without a free buffer for frames this far ahead holds the presenter in
            // its swap, and the frames after it come late; one refresh less fits.
            const double waits = double(swapWaits_) / seconds;
            if (waits > kSwapWaits && aheadMost_ > 2) {
                aheadMost_ = 2;
                FRAMEGEN_LOG(ANDROID_LOG_INFO,
                             "Frames queued 2 refreshes ahead at most: %.1f swaps a second waited for a free buffer",
                             waits);
            }
            swapWaits_ = 0;
            framesProbed_ = 0;
            busyNs_ = swapNs_ = fenceNs_ = 0;
            framesIn_ = framesGenerated_ = framesSkipped_ = framesCapped_ = 0;
            reportAt_ = now + 5000000000LL;
        }
    }
    for (const InFlight& frame : inflight_) ndk().imageDelete(frame.image, frame.fence);
    inflight_.clear();
    if (packedFence_ >= 0) close(packedFence_);
    packedFence_ = -1;
    teardownEgl();
}

}  // namespace framegen
