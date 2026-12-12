#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <vector>

namespace audio {
constexpr size_t chunkFrames = 4096;
constexpr size_t ringFrames = 1 << 17;
constexpr int frequencies[] = {32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

// Interleaved stereo after conversion. Only the producer writes the head and
// only the render callback writes the tail. Discard requires a stopped reader.
class Ring {
    std::vector<float> samples;
    const size_t capacity;
    std::atomic<uint64_t> head{0}, tail{0}, discarded{0};

    template <typename Copy> void transfer(uint64_t start, size_t count, Copy copy) {
        const auto offset = start % capacity;
        const auto first = std::min(count, capacity - offset);
        copy(samples.data() + offset * 2, 0, first * 2);
        if (count > first)
            copy(samples.data(), first * 2, (count - first) * 2);
    }

  public:
    explicit Ring(size_t frames = ringFrames) : samples(frames * 2), capacity(frames) {}
    uint64_t readIndex() const { return std::max(tail.load(), discarded.load()); }
    uint64_t writeIndex() const { return head.load(); }
    size_t freeFrames() const { return capacity - (writeIndex() - readIndex()); }
    void discard() { discarded.store(writeIndex()); }
    size_t write(const float *data, size_t frames) {
        const auto count = std::min(frames, freeFrames());
        const auto start = writeIndex();
        transfer(start, count,
                 [data](float *dst, size_t offset, size_t n) { std::copy_n(data + offset, n, dst); });
        head.store(start + count);
        return count;
    }
    size_t read(float *data, size_t frames) {
        const auto start = readIndex();
        const auto count = std::min<size_t>(frames, writeIndex() - start);
        if (count == 0)
            return 0;
        transfer(start, count,
                 [data](const float *src, size_t offset, size_t n) { std::copy_n(src, n, data + offset); });
        tail.store(start + count);
        return count;
    }
};

// Control thread only. A seek starts a new segment at the chosen track frame.
// The render cursor counts consumed PCM, never silence inserted on underrun.
class Timeline {
    struct Segment {
        int token;
        int64_t start, offset, rate;
        int64_t end = -1;
        bool failed = false, reported = false;
    };
    std::vector<Segment> segments;

  public:
    void begin(int token, int64_t start, int64_t offset, int rate) {
        while (!segments.empty() && segments.back().start >= start)
            segments.pop_back();
        segments.push_back({token, start, offset, rate});
    }
    void finish(int64_t end, bool failed = false) {
        if (segments.empty() || segments.back().end >= 0)
            return;
        segments.back().end = end;
        segments.back().failed = failed;
    }
    double position(int64_t read) const {
        for (auto it = segments.rbegin(); it != segments.rend(); ++it) {
            if (it->start > read)
                continue;
            const auto heard = (it->end < 0 ? read : std::min(it->end, read)) - it->start;
            return it->rate > 0 ? double(it->offset + std::max<int64_t>(0, heard)) / it->rate : 0;
        }
        return 0;
    }
    bool drained(int64_t read) const {
        for (const auto &s : segments)
            if (s.end < 0 || s.end > read)
                return false;
        return true;
    }
    std::vector<int> takeEnded(int64_t read) {
        std::vector<int> ended;
        for (auto &s : segments) {
            if (s.reported || s.end < 0 || read < s.end)
                continue;
            s.reported = true;
            if (!s.failed)
                ended.push_back(s.token);
        }
        while (segments.size() > 1 && segments.front().reported)
            segments.erase(segments.begin());
        return ended;
    }
};

struct Ramp {
    enum Kind { Steady, In, Out };
    static constexpr uint64_t mask = (1ULL << 40) - 1;
    uint64_t packed;
    Ramp(uint16_t generation = 0, Kind kind = Steady, int64_t length = 0)
        : packed((uint64_t(generation) << 48) | (uint64_t(kind) << 40) |
                 std::clamp<int64_t>(length, 0, mask)) {}
    Kind kind() const { return Kind((packed >> 40) & 255); }
    int64_t length() const { return packed & mask; }
    bool done(int64_t frame) const { return kind() == Steady || frame >= length(); }
    float gain(int64_t frame) const {
        if (done(frame))
            return kind() == Out ? 0 : 1;
        const float angle = float(std::max<int64_t>(0, frame)) / float(length()) * float(M_PI_2);
        return kind() == In ? std::sin(angle) : std::cos(angle);
    }
};

struct Dsp {
    struct Band {
        double b0 = 1, b1 = 0, b2 = 0, a2 = 0;
        double z1[2]{}, z2[2]{};
        float sample(float x, int c) {
            const double y = b0 * x + z1[c];
            z1[c] = b1 * (x - y) + z2[c];
            z2[c] = b2 * x - a2 * y;
            return float(y);
        }
    };
    std::array<Band, 10> bands{};
    float gains[10]{};
    int rate = 0;
    float width = 1, preamp = 1;
    void configure(int hz, float db, float stereo, const float *eq) {
        width = std::clamp(stereo, 0.f, 2.f);
        preamp = std::pow(10.f, std::clamp(db, -12.f, 12.f) / 20.f);
        for (int i = 0; i < 10; ++i) {
            if (hz == rate && gains[i] == eq[i])
                continue;
            auto &band = bands[i];
            band = {};
            gains[i] = eq[i];
            if (eq[i] == 0 || 2 * frequencies[i] >= hz)
                continue;
            // Peaking EQ, one octave bandwidth with bilinear frequency warping.
            const double w = 2 * M_PI * frequencies[i] / hz;
            const double alpha = std::sin(w) * std::sinh(M_LN2 * 0.5 * w / std::sin(w));
            const double a = std::pow(10., eq[i] / 40.);
            const double a0 = 1 + alpha / a;
            band.b0 = (1 + alpha * a) / a0;
            band.b1 = -2 * std::cos(w) / a0;
            band.b2 = (1 - alpha * a) / a0;
            band.a2 = (1 - alpha / a) / a0;
        }
        rate = hz;
    }
    void process(float &left, float &right) {
        for (int i = 0; i < 10; ++i) {
            if (gains[i] == 0)
                continue;
            left = bands[i].sample(left, 0);
            right = bands[i].sample(right, 1);
        }
        if (width != 1) {
            const float mid = (left + right) * .5f, side = (left - right) * .5f * width;
            left = mid + side;
            right = mid - side;
        }
        left *= preamp;
        right *= preamp;
    }
};
} // namespace audio
