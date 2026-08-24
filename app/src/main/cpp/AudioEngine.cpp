#include "AudioEngine.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <new>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>

namespace {
constexpr int64_t kMaximumWavBytes = 512LL * 1024LL * 1024LL;
constexpr size_t kDecodeChunkSamples = 4096;
constexpr double kTwoPi = 6.28318530717958647692;
constexpr uint64_t kMiB = 1024ULL * 1024ULL;
// A 32-bit process has substantially less contiguous virtual address space. These caps cover
// decoded sample storage only and intentionally leave room for Android, Compose and Oboe.
constexpr uint64_t kDecodedPcmBudgetBytes = sizeof(void*) <= 4 ? 192ULL * kMiB : 384ULL * kMiB;
constexpr float kPcm16ToFloat = 1.0F / 32768.0F;

uint16_t readLe16(const uint8_t* value) {
    return static_cast<uint16_t>(value[0] | (value[1] << 8U));
}

uint32_t readLe32(const uint8_t* value) {
    return static_cast<uint32_t>(value[0]) |
        (static_cast<uint32_t>(value[1]) << 8U) |
        (static_cast<uint32_t>(value[2]) << 16U) |
        (static_cast<uint32_t>(value[3]) << 24U);
}

bool readExact(int fd, int64_t offset, void* target, size_t size) {
    auto* destination = static_cast<uint8_t*>(target);
    size_t complete = 0;
    while (complete < size) {
        const ssize_t result = pread(fd, destination + complete, size - complete, offset + complete);
        if (result <= 0) return false;
        complete += static_cast<size_t>(result);
    }
    return true;
}

float finiteOr(float value, float fallback) noexcept {
    return std::isfinite(value) ? value : fallback;
}

double finiteOr(double value, double fallback) noexcept {
    return std::isfinite(value) ? value : fallback;
}

float limited(float sample) noexcept {
    return std::clamp(finiteOr(sample, 0.0F), -0.98F, 0.98F);
}

int16_t floatToPcm16(float sample) noexcept {
    const float finiteSample = finiteOr(sample, 0.0F);
    if (finiteSample <= -1.0F) return std::numeric_limits<int16_t>::min();
    if (finiteSample >= 1.0F) return std::numeric_limits<int16_t>::max();
    return static_cast<int16_t>(std::lround(finiteSample * 32767.0F));
}

constexpr bool fitsWithinBudget(uint64_t resident, uint64_t reserved,
                                uint64_t requested) noexcept {
    return resident <= kDecodedPcmBudgetBytes &&
        reserved <= kDecodedPcmBudgetBytes - resident &&
        requested <= kDecodedPcmBudgetBytes - resident - reserved;
}

class CallbackScope final {
public:
    explicit CallbackScope(std::atomic<int32_t>& activeCallbacks) noexcept
        : activeCallbacks_(activeCallbacks) {
        activeCallbacks_.fetch_add(1, std::memory_order_seq_cst);
    }

    ~CallbackScope() {
        activeCallbacks_.fetch_sub(1, std::memory_order_release);
    }

private:
    std::atomic<int32_t>& activeCallbacks_;
};

constexpr int32_t framesBeforeTimelineEnd(
    int64_t startFrame, int32_t requestedFrames, int64_t durationFrames) noexcept {
    if (requestedFrames <= 0 || startFrame >= durationFrames) return 0;
    const int64_t remaining = durationFrames - startFrame;
    return static_cast<int32_t>(std::min<int64_t>(remaining, requestedFrames));
}

constexpr int64_t saturatingFrameAdd(int64_t left, int64_t right) noexcept {
    return left > std::numeric_limits<int64_t>::max() - right
        ? std::numeric_limits<int64_t>::max()
        : left + right;
}

static_assert(framesBeforeTimelineEnd(90, 20, 100) == 10);
static_assert(framesBeforeTimelineEnd(100, 20, 100) == 0);
static_assert(framesBeforeTimelineEnd(0, 20, 100) == 20);
static_assert(saturatingFrameAdd(std::numeric_limits<int64_t>::max() - 2, 3) ==
              std::numeric_limits<int64_t>::max());
static_assert(fitsWithinBudget(0, 0, kDecodedPcmBudgetBytes));
static_assert(!fitsWithinBudget(kDecodedPcmBudgetBytes, 0, 1));
static_assert(!fitsWithinBudget(kDecodedPcmBudgetBytes - 1, 2, 0));
}

AudioEngine::AudioEngine() {
    for (int32_t index = 0; index < kMaxTracks; ++index) {
        trackGains_[index].store(1.0F, std::memory_order_relaxed);
        trackPans_[index].store(0.0F, std::memory_order_relaxed);
        mainSends_[index].store(1.0F, std::memory_order_relaxed);
        monitorSends_[index].store(0.5F, std::memory_order_relaxed);
        trackMuted_[index].store(false, std::memory_order_relaxed);
        trackSoloed_[index].store(false, std::memory_order_relaxed);
        trackSoloSafe_[index].store(false, std::memory_order_relaxed);
        trackPeaks_[index].store(0.0F, std::memory_order_relaxed);
        trackStartOffsets_[index].store(0, std::memory_order_relaxed);
        trackSourceStartFrames_[index].store(0, std::memory_order_relaxed);
        trackSourceEndFrames_[index].store(-1, std::memory_order_relaxed);
    }
}

bool AudioEngine::open(int32_t requestedSampleRate, int32_t requestedChannels) {
    std::scoped_lock lock(controlMutex_);
    if (closing_) {
        setError("Open failed: output stream is still closing");
        return false;
    }
    if (stream_ && open_.load(std::memory_order_acquire)) return true;
    // onErrorAfterClose normally clears this. Keeping this defensive branch prevents a closed
    // stream left by an interrupted/error callback from making a future open look successful.
    if (stream_) stream_.reset();
    transportFrames_.store(0, std::memory_order_relaxed);
    playing_.store(false, std::memory_order_relaxed);
    open_.store(false, std::memory_order_release);
    setError("");

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setFormat(oboe::AudioFormat::Float)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setChannelCount(requestedChannels)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormatConversionAllowed(true)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (requestedSampleRate > 0) builder.setSampleRate(requestedSampleRate);
    auto result = builder.openStream(stream_);
    if (result != oboe::Result::OK || !stream_) {
        setError(std::string("Open failed: ") + oboe::convertToText(result));
        stream_.reset();
        return false;
    }
    sampleRate_.store(stream_->getSampleRate(), std::memory_order_relaxed);
    channelCount_.store(stream_->getChannelCount(), std::memory_order_relaxed);
    framesPerBurst_.store(stream_->getFramesPerBurst(), std::memory_order_relaxed);
    open_.store(true, std::memory_order_release);
    return true;
}

void AudioEngine::close() {
    std::shared_ptr<oboe::AudioStream> streamToClose;
    {
        std::scoped_lock lock(controlMutex_);
        if (closing_) return;
        closing_ = true;
        playing_.store(false, std::memory_order_seq_cst);
        open_.store(false, std::memory_order_release);
        streamToClose = std::move(stream_);
        sampleRate_.store(0, std::memory_order_relaxed);
        channelCount_.store(0, std::memory_order_relaxed);
        framesPerBurst_.store(0, std::memory_order_relaxed);
    }
    // Never close while holding controlMutex_: Oboe may dispatch onErrorAfterClose as part of
    // shutdown, and that callback also needs the mutex to retire the matching stream safely.
    if (streamToClose) {
        streamToClose->requestStop();
        streamToClose->close();
    }
    {
        std::scoped_lock lock(controlMutex_);
        closing_ = false;
    }
}

int32_t AudioEngine::loadWavTrack(int32_t trackIndex, int fd) {
    if (trackIndex < 0 || trackIndex >= kMaxTracks || fd < 0 || isPlaying()) {
        return kLoadBusyOrInvalidArgument;
    }
    uint64_t loadGeneration = 0;
    {
        std::scoped_lock lock(controlMutex_);
        if (playing_.load(std::memory_order_seq_cst)) return kLoadBusyOrInvalidArgument;
        loadGeneration = ++trackLoadGenerations_[trackIndex];
    }
    struct stat fileInfo{};
    if (fstat(fd, &fileInfo) != 0 || fileInfo.st_size < 44 ||
        fileInfo.st_size > kMaximumWavBytes) return kLoadInvalidFileSize;
    uint8_t riff[12]{};
    if (!readExact(fd, 0, riff, sizeof(riff)) ||
        std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) {
        return kLoadInvalidRiffHeader;
    }

    uint16_t format = 0;
    uint16_t channels = 0;
    uint32_t sourceRate = 0;
    uint16_t bits = 0;
    int64_t dataOffset = -1;
    uint32_t dataSize = 0;
    int64_t offset = 12;
    while (offset + 8 <= fileInfo.st_size) {
        uint8_t header[8]{};
        if (!readExact(fd, offset, header, sizeof(header))) return kLoadInvalidChunk;
        const uint32_t chunkSize = readLe32(header + 4);
        const int64_t contentOffset = offset + 8;
        if (contentOffset + chunkSize > fileInfo.st_size) return kLoadInvalidChunk;
        if (std::memcmp(header, "fmt ", 4) == 0 && chunkSize >= 16) {
            uint8_t fmt[16]{};
            if (!readExact(fd, contentOffset, fmt, sizeof(fmt))) return kLoadInvalidChunk;
            format = readLe16(fmt);
            channels = readLe16(fmt + 2);
            sourceRate = readLe32(fmt + 4);
            bits = readLe16(fmt + 14);
        } else if (std::memcmp(header, "data", 4) == 0) {
            dataOffset = contentOffset;
            dataSize = chunkSize;
        }
        offset = contentOffset + chunkSize + (chunkSize & 1U);
    }
    if (dataOffset < 0 || channels < 1 || channels > 2 || sourceRate == 0) {
        return kLoadInvalidFormatMetadata;
    }
    const bool supportedPcm = format == 1 && (bits == 8 || bits == 16 || bits == 24 || bits == 32);
    const bool supportedFloat = format == 3 && bits == 32;
    if (!supportedPcm && !supportedFloat) return kLoadUnsupportedEncoding;
    const int32_t bytesPerSample = bits / 8;
    if (bytesPerSample <= 0 || dataSize % bytesPerSample != 0) {
        return kLoadInvalidSampleLayout;
    }
    const int64_t sampleCount = dataSize / bytesPerSample;
    if (sampleCount <= 0 || sampleCount % channels != 0 ||
        static_cast<uint64_t>(sampleCount) >
            static_cast<uint64_t>(std::numeric_limits<size_t>::max()) / sizeof(int16_t)) {
        return kLoadInvalidSampleLayout;
    }
    const uint64_t requestedSampleBytes = static_cast<uint64_t>(sampleCount) * sizeof(int16_t);

    {
        std::scoped_lock lock(controlMutex_);
        if (playing_.load(std::memory_order_seq_cst)) return kLoadBusyOrInvalidArgument;
        if (trackLoadGenerations_[trackIndex] != loadGeneration) return kLoadSuperseded;
        // Reserve before allocation. resident + all in-flight decodes must fit, including the old
        // buffer during an atomic slot replacement, so a successful load cannot transiently OOM.
        if (!fitsWithinBudget(residentSampleBytes_, reservedSampleBytes_, requestedSampleBytes)) {
            return kLoadMemoryBudgetExceeded;
        }
        reservedSampleBytes_ += requestedSampleBytes;
    }

    const auto releaseReservation = [this, requestedSampleBytes]() noexcept {
        std::scoped_lock lock(controlMutex_);
        if (reservedSampleBytes_ >= requestedSampleBytes) {
            reservedSampleBytes_ -= requestedSampleBytes;
        } else {
            reservedSampleBytes_ = 0;
        }
    };

    WavTrack decoded;
    decoded.samples.reset(new (std::nothrow) int16_t[static_cast<size_t>(sampleCount)]);
    if (!decoded.samples) {
        releaseReservation();
        return kLoadAllocationFailed;
    }
    decoded.sampleBytes = requestedSampleBytes;
    decoded.channels = channels;
    decoded.sampleRate = static_cast<int32_t>(sourceRate);
    decoded.frameCount = sampleCount / channels;
    std::array<uint8_t, kDecodeChunkSamples * sizeof(float)> bytes{};
    for (int64_t chunkStart = 0; chunkStart < sampleCount; chunkStart += kDecodeChunkSamples) {
        const size_t samplesThisChunk = static_cast<size_t>(
            std::min<int64_t>(kDecodeChunkSamples, sampleCount - chunkStart));
        const size_t bytesThisChunk = samplesThisChunk * bytesPerSample;
        if (!readExact(fd, dataOffset + chunkStart * bytesPerSample,
                       bytes.data(), bytesThisChunk)) {
            decoded = WavTrack{};
            releaseReservation();
            return kLoadReadFailed;
        }
        for (size_t chunkSample = 0; chunkSample < samplesThisChunk; ++chunkSample) {
            const uint8_t* source = bytes.data() + chunkSample * bytesPerSample;
            int16_t value = 0;
            if (format == 3) {
                float floatValue = 0.0F;
                std::memcpy(&floatValue, source, sizeof(floatValue));
                value = floatToPcm16(floatValue);
            } else if (bits == 8) {
                value = static_cast<int16_t>((static_cast<int32_t>(source[0]) - 128) * 256);
            } else if (bits == 16) {
                const uint16_t raw = readLe16(source);
                value = static_cast<int16_t>(raw <= 0x7FFFU ? raw : static_cast<int32_t>(raw) - 0x10000);
            } else if (bits == 24) {
                const uint16_t high = static_cast<uint16_t>(
                    (static_cast<uint32_t>(source[1]) | (static_cast<uint32_t>(source[2]) << 8U)));
                value = static_cast<int16_t>(high <= 0x7FFFU ? high : static_cast<int32_t>(high) - 0x10000);
            } else {
                const uint16_t high = static_cast<uint16_t>(readLe32(source) >> 16U);
                value = static_cast<int16_t>(high <= 0x7FFFU ? high : static_cast<int32_t>(high) - 0x10000);
            }
            decoded.samples[static_cast<size_t>(chunkStart) + chunkSample] = value;
        }
    }

    std::scoped_lock lock(controlMutex_);
    if (playing_.load(std::memory_order_seq_cst) ||
        trackLoadGenerations_[trackIndex] != loadGeneration) {
        // Free before releasing the reservation so another loader cannot allocate against bytes
        // that are still transiently live in this failed decode.
        decoded = WavTrack{};
        reservedSampleBytes_ -= requestedSampleBytes;
        return playing_.load(std::memory_order_seq_cst)
            ? kLoadBusyOrInvalidArgument
            : kLoadSuperseded;
    }
    waitForCallbacksToQuiesce();
    const uint64_t oldSampleBytes = tracks_[trackIndex].sampleBytes;
    tracks_[trackIndex] = std::move(decoded);
    residentSampleBytes_ = residentSampleBytes_ - oldSampleBytes + requestedSampleBytes;
    reservedSampleBytes_ -= requestedSampleBytes;
    loadedTrackCount_.store(std::max(loadedTrackCount_.load(), trackIndex + 1), std::memory_order_release);
    recalculateDurationLocked();
    return kLoadOk;
}

void AudioEngine::clearTracks() {
    std::scoped_lock lock(controlMutex_);
    if (playing_.load(std::memory_order_seq_cst)) return;
    waitForCallbacksToQuiesce();
    loadedTrackCount_.store(0, std::memory_order_release);
    durationFrames_.store(0, std::memory_order_relaxed);
    minimumTimelineDurationFrames_.store(0, std::memory_order_relaxed);
    for (auto& track : tracks_) track = WavTrack{};
    residentSampleBytes_ = 0;
    for (auto& generation : trackLoadGenerations_) ++generation;
    for (auto& peak : trackPeaks_) peak.store(0.0F, std::memory_order_relaxed);
    for (auto& soloSafe : trackSoloSafe_) soloSafe.store(false, std::memory_order_relaxed);
    for (auto& offset : trackStartOffsets_) offset.store(0, std::memory_order_relaxed);
    for (auto& start : trackSourceStartFrames_) start.store(0, std::memory_order_relaxed);
    for (auto& end : trackSourceEndFrames_) end.store(-1, std::memory_order_relaxed);
}

void AudioEngine::setPlaying(bool enabled) {
    std::scoped_lock lock(controlMutex_);
    if (!enabled) {
        playing_.store(false, std::memory_order_seq_cst);
        if (stream_ && isOpen()) {
            const auto state = stream_->getState();
            if (state == oboe::StreamState::Started || state == oboe::StreamState::Starting) {
                const auto result = stream_->pause();
                if (result != oboe::Result::OK) {
                    setError(std::string("Pause failed: ") + oboe::convertToText(result));
                }
            }
        }
        waitForCallbacksToQuiesce();
        return;
    }
    if (!stream_ || !isOpen() || durationFrames_.load(std::memory_order_relaxed) <= 0) {
        playing_.store(false, std::memory_order_seq_cst);
        return;
    }
    playing_.store(true, std::memory_order_seq_cst);
    const auto result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        playing_.store(false, std::memory_order_seq_cst);
        setError(std::string("Start failed: ") + oboe::convertToText(result));
    }
}

void AudioEngine::resetTransport() {
    setPlaying(false);
    transportFrames_.store(0, std::memory_order_relaxed);
    for (auto& peak : trackPeaks_) peak.store(0.0F, std::memory_order_relaxed);
}

void AudioEngine::seekTransport(int64_t frame) noexcept {
    transportFrames_.store(
        std::clamp<int64_t>(frame, 0, durationFrames_.load(std::memory_order_relaxed)),
        std::memory_order_relaxed);
    for (auto& peak : trackPeaks_) peak.store(0.0F, std::memory_order_relaxed);
}

void AudioEngine::setTrackGain(int32_t index, float value) noexcept { if (index >= 0 && index < kMaxTracks) trackGains_[index].store(std::clamp(finiteOr(value, 0.0F), 0.0F, 2.0F)); }
void AudioEngine::setTrackPan(int32_t index, float value) noexcept { if (index >= 0 && index < kMaxTracks) trackPans_[index].store(std::clamp(finiteOr(value, 0.0F), -1.0F, 1.0F)); }
void AudioEngine::setTrackMuted(int32_t index, bool value) noexcept { if (index >= 0 && index < kMaxTracks) trackMuted_[index].store(value); }
void AudioEngine::setTrackSoloed(int32_t index, bool value) noexcept { if (index >= 0 && index < kMaxTracks) trackSoloed_[index].store(value); }
void AudioEngine::setTrackSoloSafe(int32_t index, bool value) noexcept { if (index >= 0 && index < kMaxTracks) trackSoloSafe_[index].store(value); }
void AudioEngine::setTrackSends(int32_t index, float main, float monitor) noexcept {
    if (index < 0 || index >= kMaxTracks) return;
    mainSends_[index].store(std::clamp(finiteOr(main, 0.0F), 0.0F, 2.0F));
    monitorSends_[index].store(std::clamp(finiteOr(monitor, 0.0F), 0.0F, 2.0F));
}
void AudioEngine::setTrackStartOffset(int32_t index, int64_t outputFrames) {
    if (index < 0 || index >= kMaxTracks) return;
    trackStartOffsets_[index].store(std::max<int64_t>(0, outputFrames), std::memory_order_relaxed);
    std::scoped_lock lock(controlMutex_);
    recalculateDurationLocked();
}
void AudioEngine::setTrackSourceRange(int32_t index, int64_t startFrame, int64_t endFrameExclusive) {
    if (index < 0 || index >= kMaxTracks) return;
    trackSourceStartFrames_[index].store(std::max<int64_t>(0, startFrame), std::memory_order_relaxed);
    trackSourceEndFrames_[index].store(endFrameExclusive, std::memory_order_relaxed);
    std::scoped_lock lock(controlMutex_);
    recalculateDurationLocked();
}
void AudioEngine::setTimelineDuration(int64_t outputFrames) {
    minimumTimelineDurationFrames_.store(std::max<int64_t>(0, outputFrames), std::memory_order_relaxed);
    std::scoped_lock lock(controlMutex_);
    recalculateDurationLocked();
}
void AudioEngine::setMasterGainPan(float gain, float pan) noexcept {
    masterGain_.store(std::clamp(finiteOr(gain, 0.0F), 0.0F, 2.0F), std::memory_order_relaxed);
    masterPan_.store(std::clamp(finiteOr(pan, 0.0F), -1.0F, 1.0F), std::memory_order_relaxed);
}
void AudioEngine::setOutputMode(int32_t mode) noexcept { outputMode_.store(mode == 1 ? 1 : 0); }
void AudioEngine::configureMetronome(bool enabled, double bpm, int32_t numerator,
                                    int32_t denominator, float gain, bool mainEnabled) noexcept {
    metronomeEnabled_.store(enabled, std::memory_order_relaxed);
    metronomeBpm_.store(std::clamp(finiteOr(bpm, 120.0), 20.0, 400.0), std::memory_order_relaxed);
    metronomeNumerator_.store(std::clamp(numerator, 1, 32), std::memory_order_relaxed);
    metronomeDenominator_.store(std::clamp(denominator, 1, 32), std::memory_order_relaxed);
    metronomeGain_.store(std::clamp(finiteOr(gain, 0.0F), 0.0F, 2.0F), std::memory_order_relaxed);
    metronomeMainEnabled_.store(mainEnabled, std::memory_order_relaxed);
}
void AudioEngine::panic() { setPlaying(false); }

void AudioEngine::recalculateDurationLocked() noexcept {
    const int32_t outputRate = sampleRate_.load(std::memory_order_relaxed);
    int64_t duration = minimumTimelineDurationFrames_.load(std::memory_order_relaxed);
    if (outputRate > 0) {
        const int32_t count = loadedTrackCount_.load(std::memory_order_relaxed);
        for (int32_t index = 0; index < count; ++index) {
            const auto& track = tracks_[index];
            if (track.sampleRate <= 0) continue;
            const int64_t sourceStart = std::clamp<int64_t>(
                trackSourceStartFrames_[index].load(std::memory_order_relaxed), 0, track.frameCount);
            const int64_t configuredEnd = trackSourceEndFrames_[index].load(std::memory_order_relaxed);
            const int64_t sourceEnd = configuredEnd < 0
                ? track.frameCount
                : std::clamp<int64_t>(configuredEnd, sourceStart, track.frameCount);
            const int64_t playableFrames = sourceEnd - sourceStart;
            if (playableFrames <= 0) continue;
            const int64_t audioFrames = static_cast<int64_t>(std::ceil(
                static_cast<double>(playableFrames) * outputRate / track.sampleRate));
            duration = std::max(duration, saturatingFrameAdd(
                trackStartOffsets_[index].load(std::memory_order_relaxed), audioFrames));
        }
    }
    durationFrames_.store(duration, std::memory_order_relaxed);
}

std::array<int64_t, 3> AudioEngine::trackMetadata(int32_t index) const {
    if (index < 0 || index >= kMaxTracks) return {};
    std::scoped_lock lock(controlMutex_);
    const auto& track = tracks_[index];
    return {track.channels, track.sampleRate, track.frameCount};
}

std::array<float, AudioEngine::kMaxTracks> AudioEngine::trackPeaks() const noexcept {
    std::array<float, kMaxTracks> result{};
    for (int32_t i = 0; i < kMaxTracks; ++i) result[i] = trackPeaks_[i].load();
    return result;
}

int32_t AudioEngine::bufferSizeFrames() const { std::scoped_lock lock(controlMutex_); return stream_ ? stream_->getBufferSizeInFrames() : 0; }
int32_t AudioEngine::xRunCount() const { std::scoped_lock lock(controlMutex_); if (!stream_) return 0; const auto value = stream_->getXRunCount(); return value ? value.value() : 0; }
std::string AudioEngine::lastError() const { std::scoped_lock lock(errorMutex_); return lastError_; }

oboe::DataCallbackResult AudioEngine::onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) {
    CallbackScope callbackScope(activeCallbacks_);
    auto* output = static_cast<float*>(audioData);
    const int32_t outputChannels = stream->getChannelCount();
    std::fill_n(output, numFrames * outputChannels, 0.0F);
    if (!playing_.load(std::memory_order_seq_cst)) {
        for (auto& peak : trackPeaks_) peak.store(peak.load() * 0.7F);
        return oboe::DataCallbackResult::Continue;
    }

    const int32_t count = loadedTrackCount_.load(std::memory_order_acquire);
    const int32_t outputRate = stream->getSampleRate();
    const int64_t startFrame = transportFrames_.load(std::memory_order_relaxed);
    const int64_t duration = durationFrames_.load(std::memory_order_relaxed);
    const int32_t renderFrames = framesBeforeTimelineEnd(startFrame, numFrames, duration);
    std::array<float, kMaxTracks> callbackPeaks{};
    bool anySolo = false;
    for (int32_t i = 0; i < count; ++i) {
        anySolo = anySolo || (!trackSoloSafe_[i].load() && trackSoloed_[i].load());
    }

    int32_t renderedFrames = 0;
    for (int32_t frame = 0; frame < renderFrames; ++frame) {
        if (!playing_.load(std::memory_order_seq_cst)) break;
        const int64_t transportFrame = startFrame + frame;
        float mainLeft = 0.0F;
        float mainRight = 0.0F;
        float monitor = 0.0F;
        for (int32_t index = 0; index < count; ++index) {
            const auto& track = tracks_[index];
            if (track.frameCount == 0 || track.sampleRate == 0) continue;
            const int64_t relativeFrame = transportFrame - trackStartOffsets_[index].load(std::memory_order_relaxed);
            if (relativeFrame < 0) continue;
            const int64_t sourceStart = std::clamp<int64_t>(
                trackSourceStartFrames_[index].load(std::memory_order_relaxed), 0, track.frameCount);
            const int64_t configuredEnd = trackSourceEndFrames_[index].load(std::memory_order_relaxed);
            const int64_t sourceEnd = configuredEnd < 0
                ? track.frameCount
                : std::clamp<int64_t>(configuredEnd, sourceStart, track.frameCount);
            if (sourceEnd <= sourceStart) continue;
            const double sourcePosition = sourceStart + static_cast<double>(relativeFrame) * track.sampleRate / outputRate;
            if (sourcePosition >= static_cast<double>(sourceEnd)) continue;
            const int64_t sourceFrame = static_cast<int64_t>(sourcePosition);
            if (trackMuted_[index].load() || (anySolo && !trackSoloed_[index].load() && !trackSoloSafe_[index].load())) continue;
            const int64_t nextFrame = std::min(sourceFrame + 1, sourceEnd - 1);
            const float fraction = static_cast<float>(sourcePosition - sourceFrame);
            auto sampleAt = [&](int64_t frameIndex, int32_t channel) {
                const int32_t selectedChannel = std::min(channel, track.channels - 1);
                const int16_t pcm = track.samples[
                    static_cast<size_t>(frameIndex * track.channels + selectedChannel)];
                return static_cast<float>(pcm) * kPcm16ToFloat;
            };
            float left = sampleAt(sourceFrame, 0) * (1.0F - fraction) + sampleAt(nextFrame, 0) * fraction;
            float right = sampleAt(sourceFrame, 1) * (1.0F - fraction) + sampleAt(nextFrame, 1) * fraction;
            const float gain = trackGains_[index].load();
            left *= gain;
            right *= gain;
            const float pan = trackPans_[index].load();
            if (pan < 0.0F) right *= 1.0F + pan; else left *= 1.0F - pan;
            callbackPeaks[index] = std::max(callbackPeaks[index], std::max(std::abs(left), std::abs(right)));
            const float mainSend = mainSends_[index].load();
            const float monitorSend = monitorSends_[index].load();
            mainLeft += left * mainSend;
            mainRight += right * mainSend;
            monitor += (left + right) * 0.5F * monitorSend;
        }
        const float masterGain = masterGain_.load(std::memory_order_relaxed);
        const float masterPan = masterPan_.load(std::memory_order_relaxed);
        mainLeft *= masterGain * (masterPan > 0.0F ? 1.0F - masterPan : 1.0F);
        mainRight *= masterGain * (masterPan < 0.0F ? 1.0F + masterPan : 1.0F);
        monitor *= masterGain;
        if (metronomeEnabled_.load(std::memory_order_relaxed)) {
            const double bpm = metronomeBpm_.load(std::memory_order_relaxed);
            const int32_t denominator = metronomeDenominator_.load(std::memory_order_relaxed);
            const double framesPerBeat = outputRate * 60.0 / bpm * 4.0 / denominator;
            const int64_t beatIndex = static_cast<int64_t>(std::floor(transportFrame / framesPerBeat));
            const double frameInBeat = transportFrame - beatIndex * framesPerBeat;
            const double clickFrames = outputRate * 0.035;
            if (frameInBeat >= 0.0 && frameInBeat < clickFrames) {
                const bool accent = beatIndex % metronomeNumerator_.load(std::memory_order_relaxed) == 0;
                const double seconds = frameInBeat / outputRate;
                const double frequency = accent ? 2200.0 : 1500.0;
                const float click = static_cast<float>(
                    std::sin(kTwoPi * frequency * seconds) * std::exp(-90.0 * seconds)) *
                    metronomeGain_.load(std::memory_order_relaxed);
                monitor += click;
                if (metronomeMainEnabled_.load(std::memory_order_relaxed)) {
                    mainLeft += click;
                    mainRight += click;
                }
            }
        }
        if (outputMode_.load() == 1) {
            output[frame * outputChannels] = limited((mainLeft + mainRight) * 0.5F);
            if (outputChannels > 1) output[frame * outputChannels + 1] = limited(monitor);
        } else if (outputChannels == 1) {
            output[frame] = limited((mainLeft + mainRight) * 0.5F);
        } else {
            output[frame * outputChannels] = limited(mainLeft);
            if (outputChannels > 1) output[frame * outputChannels + 1] = limited(mainRight);
        }
        ++renderedFrames;
    }
    for (int32_t i = 0; i < count; ++i) trackPeaks_[i].store(std::max(trackPeaks_[i].load() * 0.82F, callbackPeaks[i]));
    const int64_t nextFrame = std::min(startFrame + renderedFrames, duration);
    int64_t expectedFrame = startFrame;
    const bool advanced = transportFrames_.compare_exchange_strong(
        expectedFrame, nextFrame, std::memory_order_relaxed, std::memory_order_relaxed);
    if (advanced && duration > 0 && nextFrame >= duration) {
        playing_.store(false, std::memory_order_seq_cst);
        return oboe::DataCallbackResult::Stop;
    }
    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::onErrorBeforeClose(oboe::AudioStream* failedStream, oboe::Result) {
    std::scoped_lock lock(controlMutex_);
    if (stream_ && stream_.get() == failedStream) {
        // Keep the shared_ptr alive until Oboe has finished closing the native stream, while
        // preventing a concurrent open() from reporting this failing stream as healthy.
        closing_ = true;
        playing_.store(false, std::memory_order_seq_cst);
        open_.store(false, std::memory_order_release);
    }
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* failedStream, oboe::Result error) {
    bool retiredCurrentStream = false;
    {
        std::scoped_lock lock(controlMutex_);
        // An old callback must never tear down a newer stream opened after an explicit close.
        if (stream_ && stream_.get() == failedStream) {
            playing_.store(false, std::memory_order_seq_cst);
            open_.store(false, std::memory_order_release);
            stream_.reset();
            sampleRate_.store(0, std::memory_order_relaxed);
            channelCount_.store(0, std::memory_order_relaxed);
            framesPerBurst_.store(0, std::memory_order_relaxed);
            closing_ = false;
            retiredCurrentStream = true;
        }
    }
    if (retiredCurrentStream) {
        setError(std::string("Stream closed after error: ") + oboe::convertToText(error));
    }
}

void AudioEngine::setError(const std::string& message) { std::scoped_lock lock(errorMutex_); lastError_ = message; }

void AudioEngine::waitForCallbacksToQuiesce() const noexcept {
    while (activeCallbacks_.load(std::memory_order_acquire) != 0) {
        std::this_thread::yield();
    }
}
