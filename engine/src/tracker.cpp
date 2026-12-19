#include "hisn/tracker.hpp"

#include <algorithm>
#include <chrono>

namespace hisn {

namespace {

using Clock = std::chrono::steady_clock;

float elapsedMs(Clock::time_point start, Clock::time_point end) noexcept {
    return std::chrono::duration<float, std::milli>(end - start).count();
}

void boxToCenterSize(const BoundingBox& b, std::array<float, 4>& out) noexcept {
    const float w = std::max(0.0f, b.x2 - b.x1);
    const float h = std::max(0.0f, b.y2 - b.y1);
    out[0] = b.x1 + 0.5f * w;
    out[1] = b.y1 + 0.5f * h;
    out[2] = w;
    out[3] = h;
}

} // namespace

ByteTracker::ByteTracker(TrackerConfig config) noexcept
    : config_(config) {
    if (config_.detectInterval == 0) {
        config_.detectInterval = 1;
    }
    if (config_.confirmHits == 0) {
        config_.confirmHits = 1;
    }
}

void ByteTracker::setConfig(const TrackerConfig& config) noexcept {
    config_ = config;
    if (config_.detectInterval == 0) {
        config_.detectInterval = 1;
    }
    if (config_.confirmHits == 0) {
        config_.confirmHits = 1;
    }
}

void ByteTracker::reset() noexcept {
    for (auto& t : tracks_) {
        t = {};
    }
    frameCounter_ = 0;
    stats_.activeTracks = 0;
}

void ByteTracker::resetStats() noexcept {
    stats_.detectorRuns = 0;
    stats_.trackedFrames = 0;
    stats_.lastTrackerMs = 0.0f;
}

bool ByteTracker::shouldRunDetector() const noexcept {
    if (config_.detectInterval <= 1) {
        return true;
    }
    return (frameCounter_ % static_cast<uint64_t>(config_.detectInterval)) == 0;
}

float ByteTracker::computeIoU(const BoundingBox& a, const BoundingBox& b) noexcept {
    const float xx1 = std::max(a.x1, b.x1);
    const float yy1 = std::max(a.y1, b.y1);
    const float xx2 = std::min(a.x2, b.x2);
    const float yy2 = std::min(a.y2, b.y2);

    const float w = std::max(0.0f, xx2 - xx1);
    const float h = std::max(0.0f, yy2 - yy1);
    const float inter = w * h;
    if (inter <= 0.0f) {
        return 0.0f;
    }

    const float areaA = std::max(0.0f, a.x2 - a.x1) * std::max(0.0f, a.y2 - a.y1);
    const float areaB = std::max(0.0f, b.x2 - b.x1) * std::max(0.0f, b.y2 - b.y1);
    const float denom = areaA + areaB - inter;
    return denom > 0.0f ? (inter / denom) : 0.0f;
}

void ByteTracker::predictTrack(Track& t) noexcept {
    const float dt = config_.dt;
    const float dt2 = dt * dt;
    const float qPos = config_.processNoisePos;
    const float qVel = config_.processNoiseVel;

    for (std::size_t d = 0; d < 4; ++d) {
        t.pos[d] += t.vel[d] * dt;

        const float p00 = t.p00[d];
        const float p01 = t.p01[d];
        const float p11 = t.p11[d];

        t.p00[d] = p00 + 2.0f * dt * p01 + dt2 * p11 + qPos;
        t.p01[d] = p01 + dt * p11;
        t.p11[d] = p11 + qVel;
    }

    // Prevent negative predicted dimensions.
    t.pos[2] = std::max(0.0f, t.pos[2]);
    t.pos[3] = std::max(0.0f, t.pos[3]);
    ++t.age;
}

void ByteTracker::updateTrack(Track& t, const BoundingBox& det) noexcept {
    std::array<float, 4> z{};
    boxToCenterSize(det, z);

    const float r = std::max(1e-6f, config_.measurementNoise);
    for (std::size_t d = 0; d < 4; ++d) {
        const float innovation = z[d] - t.pos[d];
        const float s = std::max(1e-6f, t.p00[d] + r);
        const float k0 = t.p00[d] / s;
        const float k1 = t.p01[d] / s;

        t.pos[d] += k0 * innovation;
        t.vel[d] += k1 * innovation;

        const float p00Old = t.p00[d];
        const float p01Old = t.p01[d];
        t.p00[d] = std::max(0.0f, (1.0f - k0) * p00Old);
        t.p01[d] = (1.0f - k0) * p01Old;
        t.p11[d] = std::max(0.0f, t.p11[d] - k1 * p01Old);
    }

    t.pos[2] = std::max(0.0f, t.pos[2]);
    t.pos[3] = std::max(0.0f, t.pos[3]);

    const float alpha = std::clamp(config_.scoreSmoothingAlpha, 0.0f, 1.0f);
    t.score = alpha * det.score + (1.0f - alpha) * t.score;
    t.classId = det.classId;
    ++t.hits;
    t.missed = 0;

    if (t.hits >= config_.confirmHits) {
        t.state = TrackState::Confirmed;
    }
}

void ByteTracker::initTrack(Track& t, const BoundingBox& det) noexcept {
    t = {};
    t.trackId = nextTrackId_++;
    if (nextTrackId_ == 0) {
        nextTrackId_ = 1;
    }
    t.classId = det.classId;
    t.score = det.score;
    t.age = 1;
    t.hits = 1;
    t.missed = 0;
    t.state = (t.hits >= config_.confirmHits) ? TrackState::Confirmed : TrackState::Tentative;

    boxToCenterSize(det, t.pos);
    t.vel.fill(0.0f);
    t.p00.fill(std::max(1e-4f, config_.measurementNoise));
    t.p01.fill(0.0f);
    t.p11.fill(1.0f);
}

BoundingBox ByteTracker::trackToBox(const Track& t) noexcept {
    const float halfW = 0.5f * std::max(0.0f, t.pos[2]);
    const float halfH = 0.5f * std::max(0.0f, t.pos[3]);
    BoundingBox b{};
    b.x1 = std::clamp(t.pos[0] - halfW, 0.0f, 1.0f);
    b.y1 = std::clamp(t.pos[1] - halfH, 0.0f, 1.0f);
    b.x2 = std::clamp(t.pos[0] + halfW, 0.0f, 1.0f);
    b.y2 = std::clamp(t.pos[1] + halfH, 0.0f, 1.0f);
    if (b.x2 < b.x1) {
        b.x2 = b.x1;
    }
    if (b.y2 < b.y1) {
        b.y2 = b.y1;
    }
    b.score = t.score;
    b.classId = t.classId;
    return b;
}

void ByteTracker::associateStage(std::span<const BoundingBox> detections,
                                 std::span<const std::size_t> detIndices,
                                 std::span<bool> trackMatched,
                                 std::span<bool> detMatched) noexcept {
    // Greedy highest-IoU matching using fixed-capacity arrays (zero allocations).
    while (true) {
        float bestIoU = config_.matchIouThreshold;
        std::size_t bestTrack = kMaxTracks;
        std::size_t bestDet = kMaxDetections;

        for (std::size_t ti = 0; ti < kMaxTracks; ++ti) {
            const Track& t = tracks_[ti];
            if (t.state == TrackState::Inactive || trackMatched[ti]) {
                continue;
            }
            const BoundingBox predBox = trackToBox(t);

            for (std::size_t di = 0; di < detIndices.size(); ++di) {
                const std::size_t detIdx = detIndices[di];
                if (detMatched[detIdx]) {
                    continue;
                }
                const BoundingBox& det = detections[detIdx];
                if (det.classId != t.classId) {
                    continue;
                }
                const float iou = computeIoU(predBox, det);
                if (iou >= bestIoU) {
                    bestIoU = iou;
                    bestTrack = ti;
                    bestDet = detIdx;
                }
            }
        }

        if (bestTrack == kMaxTracks || bestDet == kMaxDetections) {
            break;
        }

        updateTrack(tracks_[bestTrack], detections[bestDet]);
        trackMatched[bestTrack] = true;
        detMatched[bestDet] = true;
    }
}

std::size_t ByteTracker::emitConfirmedBoxes(std::span<BoundingBox> outBoxes) const noexcept {
    std::size_t outCount = 0;
    for (std::size_t i = 0; i < kMaxTracks && outCount < outBoxes.size(); ++i) {
        if (tracks_[i].state == TrackState::Confirmed) {
            outBoxes[outCount++] = trackToBox(tracks_[i]);
        }
    }
    return outCount;
}

uint32_t ByteTracker::recountActiveTracks() noexcept {
    uint32_t active = 0;
    for (const auto& t : tracks_) {
        if (t.state != TrackState::Inactive) {
            ++active;
        }
    }
    stats_.activeTracks = active;
    return active;
}

std::size_t ByteTracker::predict(std::span<BoundingBox> outBoxes) noexcept {
    const auto t0 = Clock::now();

    for (auto& t : tracks_) {
        if (t.state == TrackState::Inactive) {
            continue;
        }
        predictTrack(t);
    }

    const std::size_t outCount = emitConfirmedBoxes(outBoxes);
    recountActiveTracks();
    ++frameCounter_;
    ++stats_.trackedFrames;
    stats_.lastTrackerMs = elapsedMs(t0, Clock::now());
    return outCount;
}

std::size_t ByteTracker::update(std::span<const BoundingBox> detections,
                                std::span<BoundingBox> outBoxes) noexcept {
    const auto t0 = Clock::now();

    // Step 1: Kalman prediction for all active tracks.
    for (auto& t : tracks_) {
        if (t.state != TrackState::Inactive) {
            predictTrack(t);
        }
    }

    // Step 2: Partition detections into high-score and low-score buckets (capped, zero alloc).
    const std::size_t detCount = std::min(detections.size(), kMaxDetections);
    std::size_t highCount = 0;
    std::size_t lowCount = 0;
    for (std::size_t i = 0; i < detCount; ++i) {
        const float score = detections[i].score;
        if (score >= config_.highScoreThreshold) {
            highDetIndices_[highCount++] = i;
        } else if (score >= config_.lowScoreThreshold) {
            lowDetIndices_[lowCount++] = i;
        }
    }

    trackMatched_.fill(false);
    detMatched_.fill(false);

    // Step 3: ByteTrack Stage 1 — associate high-score detections with active tracks.
    associateStage(
        std::span<const BoundingBox>(detections.data(), detCount),
        std::span<const std::size_t>(highDetIndices_.data(), highCount),
        trackMatched_,
        detMatched_);

    // Step 4: ByteTrack Stage 2 — recover unmatched tracks using low-score detections.
    associateStage(
        std::span<const BoundingBox>(detections.data(), detCount),
        std::span<const std::size_t>(lowDetIndices_.data(), lowCount),
        trackMatched_,
        detMatched_);

    // Step 5: Increment missed count and expire stale unmatched tracks.
    for (std::size_t i = 0; i < kMaxTracks; ++i) {
        Track& t = tracks_[i];
        if (t.state == TrackState::Inactive || trackMatched_[i]) {
            continue;
        }
        ++t.missed;
        if (t.missed > config_.maxMissed) {
            t = {};
        }
    }

    // Step 6: Spawn new tracks from unmatched high-score detections only.
    for (std::size_t i = 0; i < highCount; ++i) {
        const std::size_t detIdx = highDetIndices_[i];
        if (detMatched_[detIdx]) {
            continue;
        }
        for (std::size_t ti = 0; ti < kMaxTracks; ++ti) {
            if (tracks_[ti].state == TrackState::Inactive) {
                initTrack(tracks_[ti], detections[detIdx]);
                break;
            }
        }
    }

    const std::size_t outCount = emitConfirmedBoxes(outBoxes);
    recountActiveTracks();
    ++frameCounter_;
    ++stats_.detectorRuns;
    stats_.lastTrackerMs = elapsedMs(t0, Clock::now());
    return outCount;
}

std::size_t ByteTracker::getActiveTracks(std::span<TrackedBox> outTracks) const noexcept {
    std::size_t outCount = 0;
    for (std::size_t i = 0; i < kMaxTracks && outCount < outTracks.size(); ++i) {
        const Track& t = tracks_[i];
        if (t.state == TrackState::Inactive) {
            continue;
        }
        outTracks[outCount++] = TrackedBox{
            t.trackId,
            trackToBox(t),
            t.age,
            t.hits,
            t.missed,
            t.state == TrackState::Confirmed
        };
    }
    return outCount;
}

} // namespace hisn
