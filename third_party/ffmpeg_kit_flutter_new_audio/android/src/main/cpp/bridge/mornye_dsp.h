// The player's equalizer, compressor, boost and limiter, applied to each playing voice before ReplayGain, fades and
// the volume (au_set_voice_dsp()). configure() runs on a caller's thread, the rest on the audio callback, which does
// not allocate and never waits for the caller.
#pragma once

#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>
#include <mutex>

namespace mornye_dsp {

constexpr int kBands = 31;
constexpr int kChannels = 8;
enum Type { kPeak = 0, kLowShelf = 1, kHighShelf = 2 };

struct Filter {
    int type;
    double freq, gain, q; // the graphic equalizer uses freq and gain only
};

struct Config {
    bool enabled = false, compressor = false, limiter = true, parametric = false;
    double inputGain = 0, balance = 0, attack = 10, release = 150, threshold = -18, ratio = 3;
    int count = 0;
    Filter bands[kBands] = {};
};

struct Biquad {
    double b0, b1, b2, a1, a2;
};

// No audio is this loud (+200 dB): a broken sample or a filter that ran away. NaN is not `<=` anything either.
constexpr double kBroken = 1e10;

inline bool usable(double x) { return std::abs(x) <= kBroken; }

// The RBJ audio EQ cookbook, as the Media3 engine's ParametricEqualizer
inline Biquad biquad(int type, double rate, double freq, double gain, double q, double top = 0.45) {
    const double w = 2 * M_PI * std::min(freq, rate * top) / rate, c = std::cos(w);
    const double alpha = std::sin(w) / (2 * q), A = std::pow(10.0, gain / 40);
    double b0, b1, b2, a0, a1, a2;
    if (type == kPeak) {
        b0 = 1 + alpha * A, b1 = -2 * c, b2 = 1 - alpha * A;
        a0 = 1 + alpha / A, a1 = -2 * c, a2 = 1 - alpha / A;
    } else {
        const double s = type == kLowShelf ? 1 : -1, beta = 2 * std::sqrt(A) * alpha;
        b0 = A * ((A + 1) - s * (A - 1) * c + beta);
        b1 = s * 2 * A * ((A - 1) - s * (A + 1) * c);
        b2 = A * ((A + 1) - s * (A - 1) * c - beta);
        a0 = (A + 1) + s * (A - 1) * c + beta;
        a1 = -s * 2 * ((A - 1) + s * (A + 1) * c);
        a2 = (A + 1) + s * (A - 1) * c - beta;
    }
    return {b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0};
}

inline double responseDb(const Biquad &f, double rate, double freq) {
    const std::complex<double> z = std::polar(1.0, -2 * M_PI * freq / rate);
    return 20 * std::log10(std::abs((f.b0 + z * (f.b1 + z * f.b2)) / (1.0 + z * (f.a1 + z * f.a2))));
}

// The sections for a configuration at `rate`. The graphic equalizer is a shelf at each end with peaks between, whose
// gains are solved (Newton) so that the summed response is the asked one at the band centers.
inline int design(const Config &config, double rate, Biquad *out) {
    if (!config.enabled) return 0;
    int n = 0;
    if (config.parametric) {
        for (int i = 0; i < config.count; i++) {
            const Filter &f = config.bands[i];
            if (f.gain != 0) out[n++] = biquad(f.type, rate, f.freq, f.gain, f.q);
        }
        return n;
    }
    bool flat = true;
    while (n < config.count && config.bands[n].freq <= rate * 0.49) flat &= config.bands[n++].gain == 0;
    if (flat || n < 2) return 0;

    int type[kBands];
    double freq[kBands], q[kBands], gain[kBands], m[kBands][kBands + 1];
    for (int i = 0; i < n; i++) {
        const int low = std::max(i - 1, 0), high = std::min(i + 1, n - 1);
        const double octaves = std::log2(config.bands[high].freq / config.bands[low].freq) / (high - low);
        type[i] = i == 0 ? kLowShelf : i == n - 1 ? kHighShelf : kPeak;
        freq[i] = type[i] == kPeak ? config.bands[i].freq : std::sqrt(config.bands[low].freq * config.bands[high].freq);
        q[i] = type[i] == kPeak ? std::sqrt(std::exp2(octaves)) / (std::exp2(octaves) - 1) : M_SQRT1_2;
        gain[i] = config.bands[i].gain;
    }
    for (int pass = 0; pass < 8; pass++) {
        for (int i = 0; i < n; i++) out[i] = biquad(type[i], rate, freq[i], gain[i], q[i], 0.49);
        for (int i = 0; i < n; i++) {
            const double at = config.bands[i].freq;
            m[i][n] = config.bands[i].gain;
            for (int k = 0; k < n; k++) m[i][n] -= responseDb(out[k], rate, at);
            for (int k = 0; k < n; k++) m[i][k] = responseDb(biquad(type[k], rate, freq[k], 1, q[k], 0.49), rate, at);
        }
        for (int c = 0; c < n; c++) { // Gauss-Jordan; the matrix is dominated by its diagonal
            for (int r = 0; r < n; r++) {
                if (r == c || std::abs(m[c][c]) < 1e-9) continue;
                const double factor = m[r][c] / m[c][c];
                for (int k = c; k <= n; k++) m[r][k] -= factor * m[c][k];
            }
        }
        for (int i = 0; i < n; i++)
            if (std::abs(m[i][i]) > 1e-9) gain[i] = std::clamp(gain[i] + m[i][n] / m[i][i], -40.0, 40.0);
    }
    for (int i = 0; i < n; i++) out[i] = biquad(type[i], rate, freq[i], gain[i], q[i], 0.49);
    return n;
}

struct Chain {
    int count = 0;
    Biquad sections[kBands];
    double z[kBands][kChannels][2];
    double in[2] = {1, 1}; // input gain and balance, per front channel

    double run(double x, int channel) {
        for (int i = 0; i < count; i++) {
            const Biquad &f = sections[i];
            double *s = z[i][channel];
            const double y = f.b0 * x + s[0];
            s[0] = f.b1 * x - f.a1 * y + s[1];
            s[1] = f.b2 * x - f.a2 * y;
            x = y;
        }
        if (usable(x)) return x;
        for (int i = 0; i < count; i++) z[i][channel][0] = z[i][channel][1] = 0; // or it would stay broken for good
        return 0;
    }
};

struct Voice {
    Chain chain[2]; // chain[live] plays; the other one fades out after a change
    int live = 0, rate = 0, channels = 0, fade = 0, fadeFrames = 0, handle = 0;
    uint32_t version = 0;
    double boost = 1, reduction = 0, envelope = 0, limit = 1;
};

class Processor {
public:
    // [enabled, inputGain, balance, compressor, attack, release, threshold, ratio, limiter, parametric, n,
    // n x (type, freq, gain, q)]. false = refused, nothing changed.
    bool configure(const double *v, int count) {
        if (!v || count < 11 || !std::all_of(v, v + count, [](double d) { return std::isfinite(d); })) return false;
        Config next;
        next.enabled = v[0] != 0;
        next.inputGain = std::clamp(v[1], -48.0, 12.0);
        next.balance = std::clamp(v[2], -1.0, 1.0);
        next.compressor = v[3] != 0;
        next.attack = std::clamp(v[4], 1.0, 100.0);
        next.release = std::clamp(v[5], 20.0, 1000.0);
        next.threshold = std::clamp(v[6], -60.0, 0.0);
        next.ratio = std::clamp(v[7], 1.0, 20.0);
        next.limiter = v[8] != 0;
        next.parametric = v[9] != 0;
        const double bands = v[10];
        if (next.parametric ? bands < 0 || bands > 20 : bands != 5 && bands != 10 && bands != 15 && bands != 31)
            return false;
        next.count = static_cast<int>(bands);
        if (next.count != bands || count != 11 + 4 * next.count) return false;
        for (int i = 0; i < next.count; i++) {
            const double *b = v + 11 + 4 * i;
            Filter &f = next.bands[i];
            f = {static_cast<int>(b[0]), b[1], b[2], b[3]};
            if (std::abs(f.gain) > 24) return false;
            if (next.parametric) {
                if (f.type < kPeak || f.type > kHighShelf || f.freq < 10 || f.freq > 24000 || f.q < .05 || f.q > 40)
                    return false;
            } else if (f.freq <= (i ? next.bands[i - 1].freq : 0)) {
                return false;
            }
        }
        std::lock_guard<std::mutex> lock(mutex_);
        pending_ = next;
        version_++;
        return true;
    }

    // Playback has stopped (no callback runs): forget the voices and the configuration.
    void reset() {
        std::lock_guard<std::mutex> lock(mutex_);
        pending_ = active_ = Config();
        version_ = activeVersion_ = 0;
        voices_[0] = voices_[1] = Voice();
    }

    // A crossfade takes the playing voice (0) to the fading one (1).
    void moved() {
        voices_[1] = voices_[0];
        voices_[0] = Voice();
    }

    void process(int slot, float *samples, int frames, int channels, int rate, float boost, int handle) {
        // A broken sample plays as silence, also with the equalizer off: it must not reach the mix, nor stay in the
        // filters, the compressor and the limiter, which would silence everything after it
        for (int i = 0; i < frames * channels; i++)
            if (!usable(samples[i])) samples[i] = 0;
        if (channels < 1 || channels > kChannels || rate <= 0) return;
        if (mutex_.try_lock()) {
            if (version_ != activeVersion_) active_ = pending_, activeVersion_ = version_;
            mutex_.unlock();
        }
        const Config &c = active_;
        Voice &v = voices_[slot ? 1 : 0];
        const bool fresh = v.rate != rate;
        // A change still fading in finishes first, so that no change steps
        if (fresh || (v.version != activeVersion_ && !v.fade)) retune(v, rate, channels, fresh);
        // Channels the stream did not have so far (au_set_source_layout()) start with silent filters
        if (channels > v.channels)
            for (Chain &chain : v.chain)
                for (auto &band : chain.z)
                    for (int ch = v.channels; ch < channels; ch++) band[ch][0] = band[ch][1] = 0;
        v.channels = channels;

        // A boost stays within +12 dB together with the input gain
        double want = std::max(1.0f, boost);
        if (c.enabled) want = std::max(1.0, std::min(want, std::pow(10.0, (12 - c.inputGain) / 20)));
        if (v.handle != handle) v.handle = handle, v.boost = want; // the next song takes its own boost at once
        const double boostStep = (want - v.boost) / std::max(1.0, rate * 0.02);
        const bool limiting = c.enabled ? c.limiter : want > 1;

        Chain &now = v.chain[v.live], &before = v.chain[1 - v.live];
        if (!c.enabled && want == 1 && v.boost == 1 && !v.fade && !now.count && now.in[0] == 1 && now.in[1] == 1 &&
            v.reduction == 0 && v.limit == 1)
            return; // nothing to do: the samples stay as they are

        const double attack = std::exp(-1000 / (c.attack * rate)), release = std::exp(-1000 / (c.release * rate));
        const double decay = std::exp(-100.0 / rate), recover = 1 - std::exp(-1000 / (60.0 * rate));
        const double ceiling = std::pow(10.0, -0.5 / 20);
        double frame[kChannels];
        for (int i = 0; i < frames; i++, samples += channels) {
            if (v.boost != want) {
                v.boost += boostStep;
                if (boostStep > 0 ? v.boost > want : v.boost < want) v.boost = want;
            }
            const double w = v.fade ? 1.0 - static_cast<double>(v.fade--) / v.fadeFrames : 1.0;
            double peak = 0;
            for (int ch = 0; ch < channels; ch++) {
                const double x = samples[ch] * v.boost;
                double y = now.run(channels > 1 && ch < 2 ? x * now.in[ch] : x * std::max(now.in[0], now.in[1]), ch);
                if (w < 1) {
                    const double old = before.run(
                        channels > 1 && ch < 2 ? x * before.in[ch] : x * std::max(before.in[0], before.in[1]), ch);
                    y = old + (y - old) * w;
                }
                frame[ch] = y;
                peak = std::max(peak, std::abs(y));
            }
            double target = 0; // the compressor's gain change in dB, 0 or below; 6 dB soft knee
            if (c.enabled && c.compressor) {
                v.envelope = std::max(peak, v.envelope * decay);
                const double over = 20 * std::log10(std::max(v.envelope, 1e-9)) - c.threshold;
                const double slope = 1 / c.ratio - 1;
                if (over >= 3) target = slope * over;
                else if (over > -3) target = slope * (over + 3) * (over + 3) / 12;
            }
            v.reduction = target + (v.reduction - target) * (target < v.reduction ? attack : release);
            if (target == 0 && v.reduction > -1e-4) v.reduction = 0;
            const double squeeze = v.reduction == 0 ? 1 : std::pow(10.0, v.reduction / 20);
            peak *= squeeze;
            const double need = limiting && peak > ceiling ? ceiling / peak : 1;
            v.limit = std::min(need, v.limit + (1 - v.limit) * recover);
            if (v.limit > 0.99999 && need == 1) v.limit = 1;
            for (int ch = 0; ch < channels; ch++) samples[ch] = static_cast<float>(frame[ch] * squeeze * v.limit);
        }
    }

private:
    void retune(Voice &v, int rate, int channels, bool fresh) {
        const Config &c = active_;
        const Chain &old = v.chain[v.live];
        Chain &next = v.chain[1 - v.live];
        next.count = design(c, rate, next.sections);
        const double gain = c.enabled ? std::pow(10.0, c.inputGain / 20) : 1;
        next.in[0] = gain * (c.enabled && channels > 1 && c.balance > 0 ? 1 - c.balance : 1);
        next.in[1] = gain * (c.enabled && channels > 1 && c.balance < 0 ? 1 + c.balance : 1);
        for (int i = 0; i < next.count; i++)
            for (int ch = 0; ch < kChannels; ch++)
                for (int k = 0; k < 2; k++) next.z[i][ch][k] = !fresh && next.count == old.count ? old.z[i][ch][k] : 0;
        v.live = 1 - v.live;
        v.version = activeVersion_;
        v.fade = v.fadeFrames = fresh ? 0 : rate * 3 / 100;
        v.rate = rate;
    }

    std::mutex mutex_;
    Config pending_, active_;
    uint32_t version_ = 0, activeVersion_ = 0;
    Voice voices_[2];
};

} // namespace mornye_dsp
