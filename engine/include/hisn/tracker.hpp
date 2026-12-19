#pragma once

#include "hisn/types.hpp"

#include <array>
#include <cstddef>
#include <cstdint>
#include <span>

namespace hisn {

struct TrackerConfig {
    uint32_t detectInterval = 6;       // Run detector every N frames (5-8 per ROADMAP/ADR-0004)
    float highScoreThreshold = 0.45f;  // ByteTrack stage 1 (high-confidence detections)
    float lowScoreThreshold = 0.20f;   // ByteTrack stage 2 (low-confidence recovery)
    float matchIouThreshold = 0.30f;   // Minimum IoU required for track-detection match
    uint32_t confirmHits = 1;          // Hits before track is confirmed for output
    uint32_t maxMissed = 12;           // Consecutive missed frames before expiration
    float scoreSmoothingAlpha = 0.60f; // EMA weight for new detection confidence
    float processNoisePos = 1e-2f;     // Kalman process noise for (cx, cy, w, h)
    float processNoiseVel = 1e-3f;     // Kalman process noise for (vx, vy, vw, vh)
    float measurementNoise = 5e-2f;    // Kalman measurement noise for (cx, cy, w, h)
    float dt = 1.0f;                   // Time step per frame
};

enum class TrackState : uint8_t {
    Inactive = 0,
    Tentative = 1,
    Confirmed = 2
};

struct TrackedBox {
    uint32_t trackId = 0;
    BoundingBox box{};
    uint32_t age = 0;
    uint32_t hits = 0;
    uint32_t missed = 0;
    bool confirmed = false;
};

struct TrackerStats {
    uint64_t detectorRuns = 0;
    uint64_t trackedFrames = 0;
    uint32_t activeTracks = 0;
    float lastTrackerMs = 0.0f;
};

// Fixed-capacity, zero-allocation-per-frame ByteTrack-style multi-object tracker
// with decoupled constant-velocity 2D Kalman Filter (cx, cy, w, h, vx, vy, vw, vh).
class ByteTracker {
public:
    static constexpr std::size_t kMaxTracks = 64;
    static constexpr std::size_t kMaxDetections = 64;

    explicit ByteTracker(TrackerConfig config = {}) noexcept;

    void setConfig(const TrackerConfig& config) noexcept;
    const TrackerConfig& config() const noexcept { return config_; }

    // Clears all active tracks and resets the cadence counter (e.g., on scene cut).
    void reset() noexcept;

    // Resets cumulative counters (detectorRuns, trackedFrames, lastTrackerMs).
    void resetStats() noexcept;

    // Returns true when the detector should run on the next frame based on detectInterval.
    bool shouldRunDetector() const noexcept;

    // Advances all active tracks via constant-velocity Kalman prediction on an
    // intermediate frame (no detector call). Writes confirmed track boxes to `outBoxes`.
    std::size_t predict(std::span<BoundingBox> outBoxes) noexcept;

    // Runs Kalman prediction followed by ByteTrack two-stage IoU association:
    //   Stage 1: high-score detections (>= highScoreThreshold) matched to active tracks.
    //   Stage 2: low-score detections ([lowScoreThreshold, highScoreThreshold)) matched
    //            to remaining unmatched active tracks for occlusion/drop recovery.
    // Unmatched high-score detections spawn new tracks. Expired tracks are pruned.
    std::size_t update(std::span<const BoundingBox> detections,
                       std::span<BoundingBox> outBoxes) noexcept;

    std::size_t getActiveTracks(std::span<TrackedBox> outTracks) const noexcept;
    TrackerStats stats() const noexcept { return stats_; }
    uint32_t activeTrackCount() const noexcept { return stats_.activeTracks; }

    static float computeIoU(const BoundingBox& a, const BoundingBox& b) noexcept;

private:
    struct Track {
        uint32_t trackId = 0;
        ClassId classId = ClassId::ExposedArea;
        float score = 0.0f;
        uint32_t age = 0;
        uint32_t hits = 0;
        uint32_t missed = 0;
        TrackState state = TrackState::Inactive;

        // Decoupled 2-state Kalman Filter per coordinate: {cx, cy, w, h}
        std::array<float, 4> pos{0.0f, 0.0f, 0.0f, 0.0f};
        std::array<float, 4> vel{0.0f, 0.0f, 0.0f, 0.0f};
        std::array<float, 4> p00{0.0f, 0.0f, 0.0f, 0.0f};
        std::array<float, 4> p01{0.0f, 0.0f, 0.0f, 0.0f};
        std::array<float, 4> p11{0.0f, 0.0f, 0.0f, 0.0f};
    };

    void predictTrack(Track& t) noexcept;
    void updateTrack(Track& t, const BoundingBox& det) noexcept;
    void initTrack(Track& t, const BoundingBox& det) noexcept;
    static BoundingBox trackToBox(const Track& t) noexcept;

    void associateStage(std::span<const BoundingBox> detections,
                        std::span<const std::size_t> detIndices,
                        std::span<bool> trackMatched,
                        std::span<bool> detMatched) noexcept;

    std::size_t emitConfirmedBoxes(std::span<BoundingBox> outBoxes) const noexcept;
    uint32_t recountActiveTracks() noexcept;

    TrackerConfig config_{};
    TrackerStats stats_{};
    uint32_t nextTrackId_ = 1;
    uint64_t frameCounter_ = 0;

    std::array<Track, kMaxTracks> tracks_{};
    std::array<std::size_t, kMaxDetections> highDetIndices_{};
    std::array<std::size_t, kMaxDetections> lowDetIndices_{};
    std::array<bool, kMaxTracks> trackMatched_{};
    std::array<bool, kMaxDetections> detMatched_{};
};

} // namespace hisn
