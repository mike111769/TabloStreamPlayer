#include <jni.h>
#include <android/log.h>
#include <android/api-level.h>
#include <cstdio>
#include <cstring>
#include <string>
#include <chrono>
#include <cerrno>
#include <atomic>
#include <vector>
#include <cstdint>
#include <time.h>
#include <limits>
#include <algorithm>
#include <array>
#include <condition_variable>
#include <mutex>
#include <thread>
#include <dirent.h>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#include <dlfcn.h>

#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>

extern "C" {
#include "libavcodec/avcodec.h"
#include "libavformat/avformat.h"
#include "libavfilter/avfilter.h"
#include "libavfilter/buffersrc.h"
#include "libavfilter/buffersink.h"
#include "libavutil/avutil.h"
#include "libavutil/error.h"
#include "libavutil/dict.h"
#include "libavutil/mathematics.h"
#include "libavutil/channel_layout.h"
#include "libavutil/samplefmt.h"
#include "libswscale/swscale.h"
#include "libswresample/swresample.h"
}

static std::atomic<bool> stopRequested(false);

struct PlaybackMetrics {
    std::chrono::steady_clock::time_point started{};
    std::chrono::steady_clock::time_point lastReport{};
    std::chrono::steady_clock::time_point lastRender{};
    int64_t lastPts = AV_NOPTS_VALUE;
    AVRational lastTimeBase{0, 1};
    uint64_t rendered = 0;
    uint64_t decoded = 0;
    double renderMs = 0;
    double lockMs = 0;
    double convertMs = 0;
    double postMs = 0;
    double decodeDrainMs = 0;
    double lastWallDeltaMs = 0;
    double lastPtsDeltaMs = 0;
    double audioHeadMs = 0;
};

static PlaybackMetrics playbackMetrics;
// AudioTrack playback position is the master clock for hardware video presentation.
static std::atomic<int64_t> audioMasterPtsUs{AV_NOPTS_VALUE};
static std::atomic<int64_t> audioMasterSampleNs{0};
static void writeDebug(const char *message);
static void traceEvent(const char *type, int64_t ptsUs, int64_t a, int64_t b, int64_t c, const char *detail);

struct TimeoutState {
    std::chrono::steady_clock::time_point deadline;
};

static int interruptCallback(void *opaque) {
    auto *state = static_cast<TimeoutState *>(opaque);
    return stopRequested.load() ||
        std::chrono::steady_clock::now() >= state->deadline;
}

static bool renderFrame(
    ANativeWindow *window,
    AVFrame *frame,
    SwsContext **scaleContext
) {
    if (!window || !frame) return false;

    ANativeWindow_setBuffersGeometry(
        window, frame->width, frame->height, WINDOW_FORMAT_RGBA_8888);

    ANativeWindow_Buffer buffer;

    auto lockStart = std::chrono::steady_clock::now();
    if (ANativeWindow_lock(window, &buffer, nullptr) != 0) return false;
    auto lockEnd = std::chrono::steady_clock::now();

    *scaleContext = sws_getCachedContext(
        *scaleContext,
        frame->width, frame->height,
        static_cast<AVPixelFormat>(frame->format),
        frame->width, frame->height,
        AV_PIX_FMT_RGBA,
        SWS_BILINEAR,
        nullptr, nullptr, nullptr
    );

    if (!*scaleContext) {
        ANativeWindow_unlockAndPost(window);
        return false;
    }

    uint8_t *dest[4] = {
        static_cast<uint8_t *>(buffer.bits), nullptr, nullptr, nullptr
    };
    int lines[4] = { buffer.stride * 4, 0, 0, 0 };

    auto convertStart = std::chrono::steady_clock::now();
    sws_scale(
        *scaleContext,
        frame->data,
        frame->linesize,
        0,
        frame->height,
        dest,
        lines
    );
    auto convertEnd = std::chrono::steady_clock::now();

    ANativeWindow_unlockAndPost(window);
    auto postEnd = std::chrono::steady_clock::now();

    playbackMetrics.lockMs +=
        std::chrono::duration<double, std::milli>(
            lockEnd - lockStart).count();
    playbackMetrics.convertMs +=
        std::chrono::duration<double, std::milli>(
            convertEnd - convertStart).count();
    playbackMetrics.postMs +=
        std::chrono::duration<double, std::milli>(
            postEnd - convertEnd).count();
    playbackMetrics.renderMs +=
        std::chrono::duration<double, std::milli>(
            postEnd - lockStart).count();

    return true;
}

static void drainFilter(
    AVFilterContext *sink,
    ANativeWindow *window,
    SwsContext **scaleContext,
    AVFrame *filtered
) {
    while (av_buffersink_get_frame(sink, filtered) >= 0) {
        auto now = std::chrono::steady_clock::now();
        AVRational timeBase = av_buffersink_get_time_base(sink);

        if (playbackMetrics.lastRender.time_since_epoch().count() != 0) {
            playbackMetrics.lastWallDeltaMs =
                std::chrono::duration<double, std::milli>(
                    now - playbackMetrics.lastRender).count();
        }

        if (filtered->pts != AV_NOPTS_VALUE &&
            playbackMetrics.lastPts != AV_NOPTS_VALUE &&
            timeBase.num > 0 && timeBase.den > 0) {
            int64_t delta = filtered->pts - playbackMetrics.lastPts;
            playbackMetrics.lastPtsDeltaMs =
                delta * av_q2d(timeBase) * 1000.0;
        }

        if (renderFrame(window, filtered, scaleContext)) {
            playbackMetrics.rendered++;
            playbackMetrics.lastRender =
                std::chrono::steady_clock::now();
        }

        if (filtered->pts != AV_NOPTS_VALUE) {
            playbackMetrics.lastPts = filtered->pts;
            playbackMetrics.lastTimeBase = timeBase;
        }

        auto reportNow = std::chrono::steady_clock::now();
        if (reportNow - playbackMetrics.lastReport >=
            std::chrono::seconds(2)) {
            double elapsed = std::chrono::duration<double>(
                reportNow - playbackMetrics.started).count();
            double interval = std::chrono::duration<double>(
                reportNow - playbackMetrics.lastReport).count();

            char info[512];
            snprintf(info, sizeof(info),
                "PLAYBACK METRICS: frames=%llu fps=%.2f "
                "decode_drain_avg=%.2fms render_avg=%.2fms "
                "lock_avg=%.2fms convert_avg=%.2fms post_avg=%.2fms "
                "wall_delta=%.2fms pts_delta=%.2fms audio_head=%.1fms",
                static_cast<unsigned long long>(
                    playbackMetrics.rendered),
                elapsed > 0 ? playbackMetrics.rendered / elapsed : 0,
                playbackMetrics.decoded
                    ? playbackMetrics.decodeDrainMs /
                        playbackMetrics.decoded : 0,
                playbackMetrics.rendered
                    ? playbackMetrics.renderMs /
                        playbackMetrics.rendered : 0,
                playbackMetrics.rendered
                    ? playbackMetrics.lockMs /
                        playbackMetrics.rendered : 0,
                playbackMetrics.rendered
                    ? playbackMetrics.convertMs /
                        playbackMetrics.rendered : 0,
                playbackMetrics.rendered
                    ? playbackMetrics.postMs /
                        playbackMetrics.rendered : 0,
                playbackMetrics.lastWallDeltaMs,
                playbackMetrics.lastPtsDeltaMs,
                playbackMetrics.audioHeadMs
            );
            writeDebug(info);
            playbackMetrics.lastReport = reportNow;
        }

        av_frame_unref(filtered);
        if (stopRequested.load()) break;
    }
}


struct Mpeg2BitReader {
    const uint8_t *data;
    size_t bits;
    size_t pos = 0;
    bool read(unsigned count, uint32_t &value) {
        if (count > 32 || pos + count > bits) return false;
        value = 0;
        for (unsigned i = 0; i < count; ++i) {
            value = (value << 1) | ((data[pos >> 3] >> (7 - (pos & 7))) & 1);
            ++pos;
        }
        return true;
    }
};

struct Mpeg2StreamInspector {
    std::vector<uint8_t> pending;
    int width = 0, height = 0, aspectRatioCode = 0, frameRateCode = 0;
    int frameRateExtN = 0, frameRateExtD = 0;
    bool sequenceSeen = false, sequenceExtensionSeen = false;
    bool progressiveSequence = false;
    bool pictureExtensionSeen = false;
    int pictureStructure = 0;
    bool topFieldFirst = false, repeatFirstField = false, progressiveFrame = false;
    uint64_t sequenceHeaders = 0, sequenceExtensions = 0, pictureExtensions = 0;
    uint64_t reports = 0;
};

static const char *mpeg2FrameRateName(int code) {
    static const char *rates[] = {"unknown", "24000/1001", "24", "25",
        "30000/1001", "30", "50", "60000/1001", "60"};
    return code >= 1 && code <= 8 ? rates[code] : "reserved";
}

static void inspectMpeg2Segment(Mpeg2StreamInspector *info,
                                 const uint8_t *data, size_t size) {
    if (!info || !data || size < 4) return;
    const uint8_t code = data[3];
    Mpeg2BitReader br{data + 4, (size - 4) * 8};
    uint32_t v = 0;
    if (code == 0xB3 && size >= 8) {
        uint32_t w, h, aspect, rate;
        if (br.read(12,w) && br.read(12,h) && br.read(4,aspect) &&
            br.read(4,rate)) {
            info->width = static_cast<int>(w);
            info->height = static_cast<int>(h);
            info->aspectRatioCode = static_cast<int>(aspect);
            info->frameRateCode = static_cast<int>(rate);
            info->sequenceSeen = true;
            info->sequenceHeaders++;
        }
    } else if (code == 0xB5 && br.read(4,v)) {
        if (v == 1) {
            uint32_t profile, progressive, chroma, he, ve, bitrate, marker, vbv, low, n, d;
            if (br.read(8,profile) && br.read(1,progressive) &&
                br.read(2,chroma) && br.read(2,he) && br.read(2,ve) &&
                br.read(12,bitrate) && br.read(1,marker) &&
                br.read(8,vbv) && br.read(1,low) &&
                br.read(2,n) && br.read(5,d)) {
                info->progressiveSequence = progressive != 0;
                info->frameRateExtN = static_cast<int>(n);
                info->frameRateExtD = static_cast<int>(d);
                info->sequenceExtensionSeen = true;
                info->sequenceExtensions++;
            }
        } else if (v == 8) {
            uint32_t fcode, precision, structure, tff, framePred, conceal,
                     qscale, intraVlc, alternate, repeat, chroma420,
                     progressive, composite;
            if (br.read(16,fcode) && br.read(2,precision) &&
                br.read(2,structure) && br.read(1,tff) &&
                br.read(1,framePred) && br.read(1,conceal) &&
                br.read(1,qscale) && br.read(1,intraVlc) &&
                br.read(1,alternate) && br.read(1,repeat) &&
                br.read(1,chroma420) && br.read(1,progressive) &&
                br.read(1,composite)) {
                info->pictureStructure = static_cast<int>(structure);
                info->topFieldFirst = tff != 0;
                info->repeatFirstField = repeat != 0;
                info->progressiveFrame = progressive != 0;
                info->pictureExtensionSeen = true;
                info->pictureExtensions++;
            }
        }
    }
}

// MPEG-TS demux packets may split start-code segments. Keep the final segment
// until its next start code arrives so the parser never reads a partial header.
static void inspectMpeg2Packet(Mpeg2StreamInspector *info,
                               const uint8_t *data, size_t size,
                               const char *channel) {
    if (!info || !data || !size) return;
    info->pending.insert(info->pending.end(), data, data + size);
    size_t consumed = 0;
    for (size_t i = 0; i + 4 < info->pending.size(); ++i) {
        if (info->pending[i] == 0 && info->pending[i+1] == 0 &&
            info->pending[i+2] == 1) {
            if (consumed < i)
                inspectMpeg2Segment(info, info->pending.data() + consumed, i - consumed);
            consumed = i;
            i += 3;
        }
    }
    if (consumed > 0) {
        // Retain the last start-code segment, which may be incomplete.
        info->pending.erase(info->pending.begin(),
                            info->pending.begin() + static_cast<ptrdiff_t>(consumed));
    }
    if (info->pending.size() > 65536)
        info->pending.erase(info->pending.begin(), info->pending.end() - 65536);

    static const int ratesNum[] = {0,24000,24,25,30000,30,50,60000,60};
    static const int ratesDen[] = {1,1001,1,1,1001,1,1,1001,1};
    const double base = info->frameRateCode >= 1 && info->frameRateCode <= 8
        ? static_cast<double>(ratesNum[info->frameRateCode]) /
          ratesDen[info->frameRateCode] : 0.0;
    const double effective = base > 0.0
        ? base * (info->frameRateExtN + 1.0) /
          (info->frameRateExtD + 1.0) : 0.0;
    char msg[512];
    snprintf(msg, sizeof(msg),
        "MPEG2 BITSTREAM channel=%s size=%dx%d aspect_ratio_code=%d rate_code=%d rate=%s "
        "rate_ext=%d/%d effective_fps=%.3f progressive_sequence=%d "
        "picture_structure=%d top_field_first=%d repeat_first_field=%d "
        "progressive_frame=%d counts(seq/ext/pic)=%llu/%llu/%llu",
        channel ? channel : "?", info->width, info->height,
        info->aspectRatioCode, info->frameRateCode, mpeg2FrameRateName(info->frameRateCode),
        info->frameRateExtN, info->frameRateExtD, effective,
        info->sequenceExtensionSeen ? (info->progressiveSequence ? 1 : 0) : -1,
        info->pictureExtensionSeen ? info->pictureStructure : -1,
        info->pictureExtensionSeen ? (info->topFieldFirst ? 1 : 0) : -1,
        info->pictureExtensionSeen ? (info->repeatFirstField ? 1 : 0) : -1,
        info->pictureExtensionSeen ? (info->progressiveFrame ? 1 : 0) : -1,
        static_cast<unsigned long long>(info->sequenceHeaders),
        static_cast<unsigned long long>(info->sequenceExtensions),
        static_cast<unsigned long long>(info->pictureExtensions));
    if (info->reports++ < 8) {
        writeDebug(msg);
        traceEvent("MPEG2_BITSTREAM_HEADER", AV_NOPTS_VALUE,
            info->width, info->height, static_cast<int64_t>(effective * 1000.0), msg);
    }
}

struct HardwareMpeg2Decoder {
    AMediaCodec *codec = nullptr;
    bool active = false;
    uint64_t submitted = 0;
    uint64_t rendered = 0;
    std::string codecName;
    std::string failureReason;
    std::chrono::steady_clock::time_point started{};
    bool presentationBaseSet = false;
    int64_t firstPresentationTimeUs = 0;
    int64_t lastPresentationTimeUs = 0;
    int64_t presentationStartNs = 0;
    uint64_t scheduled = 0;
    std::string channelLabel;
    Mpeg2StreamInspector streamInspector;
    int64_t lastInputPtsUs = AV_NOPTS_VALUE;
    int64_t lastRawInputPtsUs = AV_NOPTS_VALUE, lastRawInputDtsUs = AV_NOPTS_VALUE;
    uint64_t inputPacketIndex = 0;
    uint64_t rawPtsBackward = 0, rawDtsBackward = 0, rawPtsGaps = 0, rawDtsGaps = 0;
    uint64_t outputDequeueWaitSamples = 0;
    int64_t outputDequeueWaitSumNs = 0, outputDequeueWaitMaxNs = 0;
    uint64_t outputBatchCount = 0, outputBatchFrames = 0, outputBatchMaxFrames = 0;
    uint64_t outputBatchPtsSpanSamples = 0;
    int64_t outputBatchPtsSpanSumUs = 0, outputBatchPtsSpanMaxUs = 0;
    uint64_t outputPtsDetailCount = 0;
    uint64_t inputPtsSamples = 0;
    int64_t inputPtsSumUs = 0, inputPtsMinUs = 0, inputPtsMaxUs = 0;
    uint64_t inputPtsBackward = 0, inputPtsGaps = 0;
    int64_t lastOutputPtsUs = AV_NOPTS_VALUE;
    int64_t lastReleaseNs = 0;
    int64_t lastNoOutputEventNs = 0;
    uint64_t outputPtsSamples = 0, releaseSamples = 0;
    int64_t outputPtsSumUs = 0, outputPtsMinUs = 0, outputPtsMaxUs = 0;
    int64_t releaseSumNs = 0, releaseMinNs = 0, releaseMaxNs = 0;
    uint64_t lateFrames = 0, veryLateFrames = 0, outputPtsBackward = 0;
    uint64_t outputPtsGaps = 0, reanchors = 0, missingPts = 0;
    int64_t lastSummaryNs = 0;
    int64_t lastTimingSummaryNs = 0;
    int64_t lastVideoPacketArrivalNs = 0;
    int64_t lastAudioPacketArrivalNs = 0;
    uint64_t packetArrivalSamples = 0, packetReadSamples = 0;
    int64_t packetArrivalSumNs = 0, packetArrivalMinNs = 0, packetArrivalMaxNs = 0;
    int64_t packetReadSumNs = 0, packetReadMaxNs = 0;
    uint64_t packetGapsOver100ms = 0, packetBurstsUnder5ms = 0;
    uint64_t inputBufferWaitSamples = 0, inputQueueSamples = 0, readToQueueSamples = 0;
    int64_t inputBufferWaitSumNs = 0, inputBufferWaitMaxNs = 0;
    int64_t inputQueueSumNs = 0, inputQueueMaxNs = 0;
    int64_t readToQueueSumNs = 0, readToQueueMaxNs = 0;
    bool renderCallbackRegistered = false;
    std::atomic<uint64_t> frameRenderedCallbacks{0};
    std::atomic<uint64_t> frameRenderedDeltaSamples{0};
    std::atomic<int64_t> lastFrameRenderedSystemNs{0};
    std::atomic<int64_t> frameRenderedDeltaSumNs{0};
    std::atomic<int64_t> frameRenderedDeltaMinNs{INT64_MAX};
    std::atomic<int64_t> frameRenderedDeltaMaxNs{0};
    std::atomic<int64_t> lastFrameRenderedPtsUs{AV_NOPTS_VALUE};
    std::atomic<uint64_t> callbackDelaySamples{0};
    std::atomic<int64_t> callbackDelaySumNs{0};
    std::atomic<int64_t> callbackDelayMaxNs{0};
    uint64_t audioClockAgeSamples = 0;
    int64_t audioClockAgeSumNs = 0;
    int64_t audioClockAgeMinNs = INT64_MAX;
    int64_t audioClockAgeMaxNs = 0;
};

static int64_t monotonicTimeNs() {
    timespec ts{};
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

// Bounded asynchronous event trace. Playback/callback threads only timestamp and
// enqueue fixed-size records; a dedicated writer thread performs all file I/O.
struct TraceEvent {
    uint64_t sequence = 0;
    int64_t monotonicNs = 0;
    int64_t wallNs = 0;
    int64_t ptsUs = AV_NOPTS_VALUE;
    int64_t a = 0, b = 0, c = 0;
    char type[32]{};
    char detail[256]{};
};

static constexpr size_t TRACE_CAPACITY = 8192;
static constexpr uint64_t TRACE_MAX_FILE_BYTES = 64ULL * 1024ULL * 1024ULL;
static std::array<TraceEvent, TRACE_CAPACITY> traceQueue{};
static size_t traceReadIndex = 0, traceWriteIndex = 0, traceCount = 0;
static std::mutex traceMutex;
static std::condition_variable traceCondition;
static std::thread traceWriterThread;
static std::atomic<bool> traceRunning{false};
static bool traceStopping = false;
static std::atomic<uint64_t> traceSequence{0};
static std::atomic<uint64_t> traceQueueDrops{0};
static std::atomic<uint64_t> traceFileCapDrops{0};
static int64_t traceMonotonicAnchorNs = 0;
static int64_t traceWallAnchorNs = 0;
static char traceSessionFilePath[320]{};

static void traceEvent(const char *type, int64_t ptsUs = AV_NOPTS_VALUE,
                       int64_t a = 0, int64_t b = 0, int64_t c = 0,
                       const char *detail = nullptr) {
    if (!traceRunning.load(std::memory_order_relaxed)) return;
    TraceEvent event{};
    event.ptsUs = ptsUs;
    event.a = a; event.b = b; event.c = c;
    snprintf(event.type, sizeof(event.type), "%s", type ? type : "EVENT");
    if (detail) snprintf(event.detail, sizeof(event.detail), "%s", detail);

    {
        std::lock_guard<std::mutex> guard(traceMutex);
        if (!traceRunning.load(std::memory_order_relaxed)) return;
        if (traceCount >= TRACE_CAPACITY) {
            traceQueueDrops.fetch_add(1, std::memory_order_relaxed);
            return;
        }
        // Assign sequence and timestamp while holding the queue lock so CSV
        // sequence order matches enqueue order even when callback threads race.
        event.sequence = traceSequence.fetch_add(1, std::memory_order_relaxed) + 1;
        event.monotonicNs = monotonicTimeNs();
        event.wallNs = traceWallAnchorNs +
            (event.monotonicNs - traceMonotonicAnchorNs);
        traceQueue[traceWriteIndex] = event;
        traceWriteIndex = (traceWriteIndex + 1) % TRACE_CAPACITY;
        ++traceCount;
    }
    traceCondition.notify_one();
}

static void configureTraceFilePath(const char *channel) {
    static const char *directory =
        "/data/user/0/com.tablostream.player.alpha/files/diagnostics";
    mkdir(directory, 0700);

    timespec wall{};
    clock_gettime(CLOCK_REALTIME, &wall);
    const time_t seconds = static_cast<time_t>(wall.tv_sec);
    struct tm localTime{};
    char stamp[32] = "unknown";
    if (localtime_r(&seconds, &localTime))
        strftime(stamp, sizeof(stamp), "%Y%m%d-%H%M%S", &localTime);

    char safeChannel[32]{};
    size_t used = 0;
    if (channel) {
        for (const char *p = channel; *p && used < sizeof(safeChannel) - 1; ++p) {
            const char c = *p;
            const bool safe = (c >= 'a' && c <= 'z') ||
                (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            safeChannel[used++] = safe ? c : '_';
        }
    }
    if (used == 0) snprintf(safeChannel, sizeof(safeChannel), "channel");

    snprintf(traceSessionFilePath, sizeof(traceSessionFilePath),
        "%s/native-trace-%s-%03d-%s.csv", directory, stamp,
        static_cast<int>(wall.tv_nsec / 1000000L), safeChannel);

    // Keep the four most recent channel captures so a multi-channel comparison
    // can be collected before the user needs to export the files.
    DIR *dir = opendir(directory);
    if (!dir) return;
    std::vector<std::pair<time_t, std::string>> existing;
    dirent *entry = nullptr;
    while ((entry = readdir(dir)) != nullptr) {
        const char *name = entry->d_name;
        const size_t length = strlen(name);
        if (strncmp(name, "native-trace-", 13) != 0 ||
            length < 17 || strcmp(name + length - 4, ".csv") != 0) continue;
        std::string fullPath = std::string(directory) + "/" + name;
        struct stat info{};
        if (stat(fullPath.c_str(), &info) == 0)
            existing.emplace_back(info.st_mtime, fullPath);
    }
    closedir(dir);
    std::sort(existing.begin(), existing.end(),
        [](const auto &left, const auto &right) {
            return left.first < right.first;
        });
    while (existing.size() > 3) {
        unlink(existing.front().second.c_str());
        existing.erase(existing.begin());
    }
}

static void traceWriter() {
    FILE *file = fopen(traceSessionFilePath, "w");
    if (!file) {
        __android_log_print(ANDROID_LOG_ERROR, "TabloFFmpeg",
            "Could not open native event trace file");
    } else {
        setvbuf(file, nullptr, _IOFBF, 64 * 1024);
        fprintf(file, "sequence,elapsed_ms,monotonic_ns,wall_local,wall_epoch_ns,event,pts_us,a,b,c,detail\n");
    }

    std::array<TraceEvent, 256> batch{};
    uint64_t bytesWritten = 0;
    bool capped = false;
    for (;;) {
        size_t count = 0;
        bool done = false;
        {
            std::unique_lock<std::mutex> lock(traceMutex);
            traceCondition.wait_for(lock, std::chrono::milliseconds(200), [] {
                return traceCount > 0 || traceStopping;
            });
            while (traceCount > 0 && count < batch.size()) {
                batch[count++] = traceQueue[traceReadIndex];
                traceReadIndex = (traceReadIndex + 1) % TRACE_CAPACITY;
                --traceCount;
            }
            done = traceStopping && traceCount == 0;
        }

        if (file) {
            for (size_t i = 0; i < count; ++i) {
                const TraceEvent &e = batch[i];
                if (capped || bytesWritten >= TRACE_MAX_FILE_BYTES - 256) {
                    capped = true;
                    traceFileCapDrops.fetch_add(1, std::memory_order_relaxed);
                    continue;
                }
                const time_t seconds = static_cast<time_t>(e.wallNs / 1000000000LL);
                const int millis = static_cast<int>((e.wallNs % 1000000000LL) / 1000000LL);
                struct tm localTime{};
                char wall[48] = "unknown";
                if (localtime_r(&seconds, &localTime)) {                    char base[32]{};
                    strftime(base, sizeof(base), "%Y-%m-%d %H:%M:%S%z", &localTime);
                    snprintf(wall, sizeof(wall), "%s.%03d", base, millis);
                }
                char detail[sizeof(e.detail) + 1]{};
                snprintf(detail, sizeof(detail), "%s", e.detail);
                for (char *p = detail; *p; ++p) {
                    if (*p == '\n' || *p == '\r' || *p == ',') *p = ';';
                }
                const int written = fprintf(file,
                    "%llu,%.3f,%lld,%s,%lld,%s,%lld,%lld,%lld,%lld,\"%s\"\n",
                    static_cast<unsigned long long>(e.sequence),
                    (e.monotonicNs - traceMonotonicAnchorNs) / 1e6,
                    static_cast<long long>(e.monotonicNs), wall,
                    static_cast<long long>(e.wallNs), e.type,
                    static_cast<long long>(e.ptsUs),
                    static_cast<long long>(e.a), static_cast<long long>(e.b),
                    static_cast<long long>(e.c), detail);
                if (written > 0) bytesWritten += static_cast<uint64_t>(written);
            }
            if (count > 0) fflush(file);
        }
        if (done) break;
    }

    if (file) {
        fprintf(file, "# TRACE_END queue_drops=%llu file_cap_drops=%llu\n",
            static_cast<unsigned long long>(traceQueueDrops.load()),
            static_cast<unsigned long long>(traceFileCapDrops.load()));
        fflush(file);
        fclose(file);
    }
}

static void startTrace(const char *channel) {
    if (traceRunning.load()) {
        {
            std::lock_guard<std::mutex> guard(traceMutex);
            traceStopping = true;
        }
        traceCondition.notify_one();
        if (traceWriterThread.joinable()) traceWriterThread.join();
    }
    {
        std::lock_guard<std::mutex> guard(traceMutex);
        traceReadIndex = traceWriteIndex = traceCount = 0;
        traceStopping = false;
    }
    traceSequence.store(0);
    traceQueueDrops.store(0);
    traceFileCapDrops.store(0);
    traceMonotonicAnchorNs = monotonicTimeNs();
    timespec wall{};
    clock_gettime(CLOCK_REALTIME, &wall);
    traceWallAnchorNs = static_cast<int64_t>(wall.tv_sec) * 1000000000LL + wall.tv_nsec;
    traceRunning.store(true);
    try {
        configureTraceFilePath(channel);
        traceWriterThread = std::thread(traceWriter);
        traceEvent("SESSION_START", AV_NOPTS_VALUE, 0, 0, 0, channel);
        traceEvent("TRACE_FILE", AV_NOPTS_VALUE, 0, 0, 0, traceSessionFilePath);
    } catch (...) {
        traceRunning.store(false);
        __android_log_print(ANDROID_LOG_ERROR, "TabloFFmpeg",
            "Could not start native event trace writer");
    }
}

static void stopTrace() {
    if (!traceRunning.exchange(false)) return;
    {
        std::lock_guard<std::mutex> guard(traceMutex);
        traceStopping = true;
    }
    traceCondition.notify_one();
    if (traceWriterThread.joinable()) traceWriterThread.join();
}

static void updateAtomicMin(std::atomic<int64_t> &target, int64_t value) {
    int64_t current = target.load();
    while (value < current && !target.compare_exchange_weak(current, value)) {}
}

static void updateAtomicMax(std::atomic<int64_t> &target, int64_t value) {
    int64_t current = target.load();
    while (value > current && !target.compare_exchange_weak(current, value)) {}
}

static void onHardwareFrameRendered(
    AMediaCodec *, void *userdata, int64_t mediaTimeUs, int64_t systemNano
) {
    auto *hw = static_cast<HardwareMpeg2Decoder *>(userdata);
    if (!hw || systemNano <= 0) return;
    hw->frameRenderedCallbacks.fetch_add(1);
    hw->lastFrameRenderedPtsUs.store(mediaTimeUs);
    const int64_t previous = hw->lastFrameRenderedSystemNs.exchange(systemNano);
    if (previous > 0 && systemNano >= previous) {
        const int64_t delta = systemNano - previous;
        hw->frameRenderedDeltaSamples.fetch_add(1);
        hw->frameRenderedDeltaSumNs.fetch_add(delta);
        updateAtomicMin(hw->frameRenderedDeltaMinNs, delta);
        updateAtomicMax(hw->frameRenderedDeltaMaxNs, delta);
    }
    const int64_t callbackNow = monotonicTimeNs();
    traceEvent("CODEC_FRAME_RENDERED_CB", mediaTimeUs,
        systemNano, callbackNow, callbackNow - systemNano, "MediaCodec onFrameRendered");
    if (callbackNow >= systemNano) {
        const int64_t delay = callbackNow - systemNano;
        hw->callbackDelaySamples.fetch_add(1);
        hw->callbackDelaySumNs.fetch_add(delay);
        updateAtomicMax(hw->callbackDelayMaxNs, delay);
    }
}

static void stopHardwareDecoder(HardwareMpeg2Decoder *hw) {
    if (!hw || !hw->codec) return;
    if (hw->renderCallbackRegistered) {
        using SetFrameRenderedCallbackFn = media_status_t (*)(
            AMediaCodec *,
            void (*)(AMediaCodec *, void *, int64_t, int64_t),
            void *
        );
        auto setCallback = reinterpret_cast<SetFrameRenderedCallbackFn>(
            dlsym(RTLD_DEFAULT, "AMediaCodec_setOnFrameRenderedCallback"));
        if (setCallback) setCallback(hw->codec, nullptr, nullptr);
        hw->renderCallbackRegistered = false;
    }
    if (hw->active) AMediaCodec_stop(hw->codec);
    AMediaCodec_delete(hw->codec);
    hw->codec = nullptr;
    hw->active = false;
}

static bool drainHardwareDecoder(HardwareMpeg2Decoder *hw) {
    if (!hw || !hw->active) return false;
    bool progress = false;
    uint64_t batchFrames = 0;
    int64_t batchFirstPtsUs = AV_NOPTS_VALUE;
    int64_t batchLastPtsUs = AV_NOPTS_VALUE;
    for (;;) {
        AMediaCodecBufferInfo info{};
        const int64_t dequeueStartNs = monotonicTimeNs();
        ssize_t status = AMediaCodec_dequeueOutputBuffer(hw->codec, &info, 0);
        const int64_t nowNs = monotonicTimeNs();
        if (dequeueStartNs > 0 && nowNs >= dequeueStartNs) {
            const int64_t waitNs = nowNs - dequeueStartNs;
            hw->outputDequeueWaitSamples++;
            hw->outputDequeueWaitSumNs += waitNs;
            hw->outputDequeueWaitMaxNs = std::max(hw->outputDequeueWaitMaxNs, waitNs);
        }
        if (status >= 0) {
            batchFrames++;
            media_status_t released = AMEDIA_OK;
            const int64_t ptsUs = info.presentationTimeUs;

            if (nowNs > 0 && ptsUs >= 0) {
                traceEvent("CODEC_OUTPUT_AVAILABLE", ptsUs,
                    static_cast<int64_t>(status), info.size, nowNs, hw->codecName.c_str());
                if (batchFirstPtsUs == AV_NOPTS_VALUE) batchFirstPtsUs = ptsUs;
                batchLastPtsUs = ptsUs;
                if (hw->outputPtsDetailCount < 24) {
                    char detail[192];
                    snprintf(detail, sizeof(detail),
                        "HW DETAIL channel=%s output_index=%llu output_pts_us=%lld dequeue_return_ns=%lld",
                        hw->channelLabel.c_str(),
                        static_cast<unsigned long long>(hw->outputPtsDetailCount),
                        static_cast<long long>(ptsUs), static_cast<long long>(nowNs));
                    writeDebug(detail);
                    hw->outputPtsDetailCount++;
                }
                const int64_t ptsDeltaUs = hw->lastOutputPtsUs != AV_NOPTS_VALUE
                    ? ptsUs - hw->lastOutputPtsUs : 0;
                if (hw->lastOutputPtsUs != AV_NOPTS_VALUE) {
                    hw->outputPtsSamples++;
                    hw->outputPtsSumUs += ptsDeltaUs;
                    if (hw->outputPtsSamples == 1) {
                        hw->outputPtsMinUs = hw->outputPtsMaxUs = ptsDeltaUs;
                    } else {
                        hw->outputPtsMinUs = std::min(hw->outputPtsMinUs, ptsDeltaUs);
                        hw->outputPtsMaxUs = std::max(hw->outputPtsMaxUs, ptsDeltaUs);
                    }
                    if (ptsDeltaUs < 0) hw->outputPtsBackward++;
                    if (ptsDeltaUs > 100000) hw->outputPtsGaps++;
                }
                if (hw->lastReleaseNs > 0) {
                    const int64_t releaseDeltaNs = nowNs - hw->lastReleaseNs;
                    hw->releaseSamples++;
                    hw->releaseSumNs += releaseDeltaNs;
                    if (hw->releaseSamples == 1) {
                        hw->releaseMinNs = hw->releaseMaxNs = releaseDeltaNs;
                    } else {
                        hw->releaseMinNs = std::min(hw->releaseMinNs, releaseDeltaNs);
                        hw->releaseMaxNs = std::max(hw->releaseMaxNs, releaseDeltaNs);
                    }
                }
                const int64_t masterPtsUs = audioMasterPtsUs.load();
                const int64_t masterSampleNs = audioMasterSampleNs.load();
                const bool audioMasterReady = masterPtsUs != AV_NOPTS_VALUE &&
                    masterSampleNs > 0;
                int64_t scheduledNs = 0;
                if (audioMasterReady) {
                    // Record how old the sampled AudioTrack clock is when each video frame is scheduled.
                    const int64_t clockAgeNs = std::max<int64_t>(0, nowNs - masterSampleNs);
                    hw->audioClockAgeSamples++;
                    hw->audioClockAgeSumNs += clockAgeNs;
                    hw->audioClockAgeMinNs = std::min(hw->audioClockAgeMinNs, clockAgeNs);
                    hw->audioClockAgeMaxNs = std::max(hw->audioClockAgeMaxNs, clockAgeNs);
                    // Map video PTS onto the AudioTrack playback clock.
                    scheduledNs = masterSampleNs +
                        (ptsUs - masterPtsUs) * 1000LL;
                } else {
                    // Preserve the independent video clock until audio has a valid PTS.
                    const bool discontinuity = !hw->presentationBaseSet ||
                        ptsDeltaUs < 0 || ptsDeltaUs > 2000000;
                    if (discontinuity) {
                        hw->firstPresentationTimeUs = ptsUs;
                        hw->presentationStartNs = nowNs + 50000000LL;
                        hw->presentationBaseSet = true;
                        if (hw->rendered > 0) hw->reanchors++;
                    }
                    scheduledNs = hw->presentationStartNs +
                        (ptsUs - hw->firstPresentationTimeUs) * 1000LL;
                }
                const int64_t latenessNs = nowNs - scheduledNs;
                if (latenessNs > 0) {
                    hw->lateFrames++;
                    if (latenessNs > 20000000LL) hw->veryLateFrames++;
                }
                const int64_t releaseStartNs = monotonicTimeNs();
                released = AMediaCodec_releaseOutputBufferAtTime(
                    hw->codec, static_cast<size_t>(status), scheduledNs);
                const int64_t releaseEndNs = monotonicTimeNs();
                traceEvent("CODEC_RELEASE_AT_TIME", ptsUs,
                    static_cast<int64_t>(status), scheduledNs, latenessNs,
                    released == AMEDIA_OK ? "release_ok" : "release_error");
                traceEvent("CODEC_RELEASE_CALL", ptsUs,
                    releaseEndNs - releaseStartNs, released,
                    static_cast<int64_t>(status),
                    "releaseOutputBufferAtTime duration_ns;status;buffer_index");
                traceEvent("AV_SYNC_SAMPLE", ptsUs,
                    masterPtsUs, masterSampleNs, scheduledNs,
                    audioMasterReady ? "audio_master_clock" : "video_fallback_clock");
                hw->lastOutputPtsUs = ptsUs;
                hw->lastPresentationTimeUs = ptsUs;
                hw->lastReleaseNs = nowNs;
                hw->scheduled++;
                if (hw->lastSummaryNs == 0 ||
                    nowNs - hw->lastSummaryNs >= 3000000000LL) {
                    char msg[768];
                    snprintf(msg, sizeof(msg),
                        "HW SUMMARY channel=%s frames=%llu "
                        "pts_delta_ms(avg/min/max)=%.2f/%.2f/%.2f "
                        "release_call_delta_ms(avg/min/max)=%.2f/%.2f/%.2f "
                        "late=%llu very_late_gt20ms=%llu pts_gaps_gt100ms=%llu "
                        "pts_backward=%llu reanchors=%llu missing_pts=%llu "
                        "input_pts_delta_ms(avg/min/max)=%.2f/%.2f/%.2f "
                        "input_backward=%llu input_gaps_gt100ms=%llu "
                        "raw_pts_backward=%llu raw_dts_backward=%llu raw_pts_gaps=%llu raw_dts_gaps=%llu "
                        "dequeue_wait_avg_max_us=%.1f/%.1f",
                        hw->channelLabel.c_str(),
                        static_cast<unsigned long long>(hw->scheduled),
                        hw->outputPtsSamples ? hw->outputPtsSumUs / 1000.0 / hw->outputPtsSamples : 0.0,
                        hw->outputPtsSamples ? hw->outputPtsMinUs / 1000.0 : 0.0,
                        hw->outputPtsSamples ? hw->outputPtsMaxUs / 1000.0 : 0.0,
                        hw->releaseSamples ? hw->releaseSumNs / 1000000.0 / hw->releaseSamples : 0.0,
                        hw->releaseSamples ? hw->releaseMinNs / 1000000.0 : 0.0,
                        hw->releaseSamples ? hw->releaseMaxNs / 1000000.0 : 0.0,
                        static_cast<unsigned long long>(hw->lateFrames),
                        static_cast<unsigned long long>(hw->veryLateFrames),
                        static_cast<unsigned long long>(hw->outputPtsGaps),
                        static_cast<unsigned long long>(hw->outputPtsBackward),
                        static_cast<unsigned long long>(hw->reanchors),
                        static_cast<unsigned long long>(hw->missingPts),
                        hw->inputPtsSamples ? hw->inputPtsSumUs / 1000.0 / hw->inputPtsSamples : 0.0,
                        hw->inputPtsSamples ? hw->inputPtsMinUs / 1000.0 : 0.0,
                        hw->inputPtsSamples ? hw->inputPtsMaxUs / 1000.0 : 0.0,
                        static_cast<unsigned long long>(hw->inputPtsBackward),
                        static_cast<unsigned long long>(hw->inputPtsGaps),
                        static_cast<unsigned long long>(hw->rawPtsBackward),
                        static_cast<unsigned long long>(hw->rawDtsBackward),
                        static_cast<unsigned long long>(hw->rawPtsGaps),
                        static_cast<unsigned long long>(hw->rawDtsGaps),
                        hw->outputDequeueWaitSamples
                            ? hw->outputDequeueWaitSumNs / 1000.0 / hw->outputDequeueWaitSamples : 0.0,
                        hw->outputDequeueWaitMaxNs / 1000.0);
                    writeDebug(msg);
                    hw->lastSummaryNs = nowNs;
                }
                if (hw->lastTimingSummaryNs == 0 ||
                    nowNs - hw->lastTimingSummaryNs >= 3000000000LL) {
                    const uint64_t renderedCount = hw->frameRenderedCallbacks.load();
                    const uint64_t renderSamples = hw->frameRenderedDeltaSamples.load();
                    const uint64_t delaySamples = hw->callbackDelaySamples.load();
                    char timing[2048];
                    snprintf(timing, sizeof(timing),
                        "TIMING SUMMARY channel=%s packet_gap_ms(avg/min/max)=%.2f/%.2f/%.2f "
                        "packet_gaps_gt100ms=%llu packet_bursts_lt5ms=%llu "
                        "av_read_ms(avg/max)=%.2f/%.2f "
                        "input_buffer_wait_ms(avg/max)=%.2f/%.2f "
                        "read_to_queue_ms(avg/max)=%.2f/%.2f input_queue_ms(avg/max)=%.3f/%.3f "
                        "surface_callbacks=%llu surface_interval_ms(avg/min/max)=%.2f/%.2f/%.2f "
                        "callback_delay_ms(avg/max)=%.2f/%.2f last_render_pts_us=%lld "
                        "decoder_output_batch_frames(avg/max)=%.2f/%llu "
                        "decoder_output_batch_pts_span_ms(avg/max)=%.2f/%.2f "
                        "audio_clock_age_ms(avg/min/max)=%.2f/%.2f/%.2f",
                        hw->channelLabel.c_str(),
                        hw->packetArrivalSamples ? hw->packetArrivalSumNs / 1e6 / hw->packetArrivalSamples : 0.0,
                        hw->packetArrivalSamples ? hw->packetArrivalMinNs / 1e6 : 0.0,
                        hw->packetArrivalSamples ? hw->packetArrivalMaxNs / 1e6 : 0.0,
                        static_cast<unsigned long long>(hw->packetGapsOver100ms),
                        static_cast<unsigned long long>(hw->packetBurstsUnder5ms),
                        hw->packetReadSamples ? hw->packetReadSumNs / 1e6 / hw->packetReadSamples : 0.0,
                        hw->packetReadMaxNs / 1e6,
                        hw->inputBufferWaitSamples ? hw->inputBufferWaitSumNs / 1e6 / hw->inputBufferWaitSamples : 0.0,
                        hw->inputBufferWaitMaxNs / 1e6,
                        hw->readToQueueSamples ? hw->readToQueueSumNs / 1e6 / hw->readToQueueSamples : 0.0,
                        hw->readToQueueMaxNs / 1e6,
                        hw->inputQueueSamples ? hw->inputQueueSumNs / 1e6 / hw->inputQueueSamples : 0.0,
                        hw->inputQueueMaxNs / 1e6,
                        static_cast<unsigned long long>(renderedCount),
                        renderSamples ? hw->frameRenderedDeltaSumNs.load() / 1e6 / renderSamples : 0.0,
                        renderSamples ? hw->frameRenderedDeltaMinNs.load() / 1e6 : 0.0,
                        renderSamples ? hw->frameRenderedDeltaMaxNs.load() / 1e6 : 0.0,
                        delaySamples ? hw->callbackDelaySumNs.load() / 1e6 / delaySamples : 0.0,
                        hw->callbackDelayMaxNs.load() / 1e6,
                        static_cast<long long>(hw->lastFrameRenderedPtsUs.load()),
                        hw->outputBatchCount ? static_cast<double>(hw->outputBatchFrames) / hw->outputBatchCount : 0.0,
                        static_cast<unsigned long long>(hw->outputBatchMaxFrames),
                        hw->outputBatchPtsSpanSamples ? hw->outputBatchPtsSpanSumUs / 1000.0 / hw->outputBatchPtsSpanSamples : 0.0,
                        hw->outputBatchPtsSpanMaxUs / 1000.0,
                        hw->audioClockAgeSamples ? hw->audioClockAgeSumNs / 1e6 / hw->audioClockAgeSamples : 0.0,
                        hw->audioClockAgeSamples ? hw->audioClockAgeMinNs / 1e6 : 0.0,
                        hw->audioClockAgeMaxNs / 1e6);
                    writeDebug(timing);
                    hw->lastTimingSummaryNs = nowNs;
                }
            } else {
                traceEvent("CODEC_OUTPUT_NO_PTS", AV_NOPTS_VALUE,
                    static_cast<int64_t>(status), info.size, nowNs,
                    "output buffer has no usable presentation timestamp");
                hw->missingPts++;
                const int64_t releaseStartNs = monotonicTimeNs();
                released = AMediaCodec_releaseOutputBuffer(
                    hw->codec, static_cast<size_t>(status), true);
                const int64_t releaseEndNs = monotonicTimeNs();
                traceEvent("CODEC_RELEASE_CALL_NO_PTS", AV_NOPTS_VALUE,
                    releaseEndNs - releaseStartNs, released,
                    static_cast<int64_t>(status),
                    "releaseOutputBuffer render=true duration_ns;status;buffer_index");
            }

            if (released != AMEDIA_OK) {
                hw->failureReason = "release output buffer failed: " + std::to_string(released);
                return false;
            }
            hw->rendered++;
            progress = true;
        } else if (status == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            AMediaFormat *out = AMediaCodec_getOutputFormat(hw->codec);
            const char *description = out ? AMediaFormat_toString(out) : nullptr;
            writeDebug(description ? description : "HARDWARE OUTPUT FORMAT CHANGED");
            traceEvent("CODEC_OUTPUT_FORMAT_CHANGED", AV_NOPTS_VALUE,
                0, 0, 0, description ? description : "output format unavailable");
            if (out) AMediaFormat_delete(out);
            progress = true;
        } else if (status == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            progress = true;
        } else if (status == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
            if (nowNs > 0 && (hw->lastNoOutputEventNs == 0 ||
                nowNs - hw->lastNoOutputEventNs >= 100000000LL)) {
                traceEvent("CODEC_OUTPUT_EMPTY", hw->lastOutputPtsUs,
                    static_cast<int64_t>(hw->submitted),
                    static_cast<int64_t>(hw->rendered), nowNs,
                    "MediaCodec dequeueOutputBuffer TRY_AGAIN_LATER");
                hw->lastNoOutputEventNs = nowNs;
            }
            if (batchFrames > 0) {
                hw->outputBatchCount++;
                hw->outputBatchFrames += batchFrames;
                hw->outputBatchMaxFrames = std::max(hw->outputBatchMaxFrames, batchFrames);
                if (batchFirstPtsUs != AV_NOPTS_VALUE && batchLastPtsUs >= batchFirstPtsUs) {
                    const int64_t spanUs = batchLastPtsUs - batchFirstPtsUs;
                    hw->outputBatchPtsSpanSamples++;
                    hw->outputBatchPtsSpanSumUs += spanUs;
                    hw->outputBatchPtsSpanMaxUs = std::max(hw->outputBatchPtsSpanMaxUs, spanUs);
                }
            }
            break;
        } else {
            hw->failureReason = "dequeueOutputBuffer returned " + std::to_string(status);
            return false;
        }
    }
    return progress;
}

static bool startHardwareDecoder(HardwareMpeg2Decoder *hw, ANativeWindow *window, int width, int height, float frameRate) {
    if (!hw || !window || width <= 0 || height <= 0) {
        if (hw) hw->failureReason = "invalid decoder arguments or video dimensions";
        return false;
    }
    hw->codec = AMediaCodec_createCodecByName("c2.amlogic.mpeg2.decoder");
    const bool explicitComponentCreated = hw->codec != nullptr;
    if (explicitComponentCreated) {
        hw->codecName = "c2.amlogic.mpeg2.decoder";
    } else {
        hw->codec = AMediaCodec_createDecoderByType("video/mpeg2");
        hw->codecName = "video/mpeg2 (platform-selected; component not queried)";
    }
    traceEvent("CODEC_CREATE_RESULT", AV_NOPTS_VALUE,
        explicitComponentCreated ? 1 : 0, hw->codec ? 1 : 0, 0,
        explicitComponentCreated
            ? "created explicitly requested c2.amlogic.mpeg2.decoder"
            : (hw->codec ? "explicit component create failed; platform MIME fallback created" :
                           "explicit component and MIME fallback create both failed"));
    if (!hw->codec) {
        hw->failureReason = "could not create an Android MPEG-2 MediaCodec";
        return false;
    }
    AMediaFormat *format = AMediaFormat_new();
    if (!format) {
        hw->failureReason = "AMediaFormat_new failed";
        stopHardwareDecoder(hw);
        return false;
    }
    AMediaFormat_setString(format, AMEDIAFORMAT_KEY_MIME, "video/mpeg2");
    AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_WIDTH, width);
    AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_HEIGHT, height);
    AMediaFormat_setInt32(format, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE, 2097152);
    if (frameRate > 0.0f) {
        AMediaFormat_setFloat(format, AMEDIAFORMAT_KEY_FRAME_RATE, frameRate);
    }
    char configInfo[256];
    snprintf(configInfo, sizeof(configInfo),
        "HW CONFIG channel=%s width=%d height=%d frame_rate=%.3f max_input_size=2097152",
        hw->channelLabel.c_str(), width, height,
        frameRate > 0.0f ? frameRate : 0.0f);
    writeDebug(configInfo);
    traceEvent("CODEC_CONFIG_REQUEST", AV_NOPTS_VALUE, width, height,
        static_cast<int64_t>(frameRate * 1000.0f), configInfo);
    const int64_t configureStartNs = monotonicTimeNs();
    media_status_t status = AMediaCodec_configure(hw->codec, format, window, nullptr, 0);
    const int64_t configureEndNs = monotonicTimeNs();
    traceEvent("CODEC_CONFIG_RESULT", AV_NOPTS_VALUE,
        status, configureEndNs - configureStartNs, 0,
        status == AMEDIA_OK ? "MediaCodec configure succeeded" : "MediaCodec configure failed");
    AMediaFormat_delete(format);
    if (status != AMEDIA_OK) {
        hw->failureReason = "AMediaCodec_configure failed: " + std::to_string(status);
        stopHardwareDecoder(hw);
        return false;
    }
    const int64_t codecStartNs = monotonicTimeNs();
    status = AMediaCodec_start(hw->codec);
    traceEvent("CODEC_START_RESULT", AV_NOPTS_VALUE,
        status, monotonicTimeNs() - codecStartNs, 0,
        status == AMEDIA_OK ? "MediaCodec start succeeded" : "MediaCodec start failed");
    if (status != AMEDIA_OK) {
        hw->failureReason = "AMediaCodec_start failed: " + std::to_string(status);
        stopHardwareDecoder(hw);
        return false;
    }
    hw->active = true;
    char activeInfo[192];
    snprintf(activeInfo, sizeof(activeInfo), "%s %dx%d fps=%.3f",
        hw->codecName.c_str(), width, height, frameRate);
    traceEvent("CODEC_ACTIVE", AV_NOPTS_VALUE, width, height,
        static_cast<int64_t>(frameRate * 1000.0f), activeInfo);
    using SetFrameRenderedCallbackFn = media_status_t (*)(
        AMediaCodec *,
        void (*)(AMediaCodec *, void *, int64_t, int64_t),
        void *
    );
    auto setCallback = reinterpret_cast<SetFrameRenderedCallbackFn>(
        dlsym(RTLD_DEFAULT, "AMediaCodec_setOnFrameRenderedCallback"));
    const int deviceApi = android_get_device_api_level();
    if (deviceApi >= 33 && setCallback) {
        media_status_t callbackStatus = setCallback(
            hw->codec, onHardwareFrameRendered, hw);
        hw->renderCallbackRegistered = callbackStatus == AMEDIA_OK;
        char callbackInfo[160];
        snprintf(callbackInfo, sizeof(callbackInfo),
            "TIMING RENDER_CALLBACK enabled=%d status=%d api=%d symbol=found",
            hw->renderCallbackRegistered ? 1 : 0,
            static_cast<int>(callbackStatus), deviceApi);
        writeDebug(callbackInfo);
    } else {
        char callbackInfo[160];
        snprintf(callbackInfo, sizeof(callbackInfo),
            "TIMING RENDER_CALLBACK unavailable api=%d symbol=%s",
            deviceApi, setCallback ? "found" : "missing");
        writeDebug(callbackInfo);
    }
    hw->submitted = hw->rendered = 0;
    hw->started = std::chrono::steady_clock::now();
    char msg[256];
    snprintf(msg, sizeof(msg), "HARDWARE DECODER ACTIVE: %s %dx%d",
        hw->codecName.c_str(), width, height);
    writeDebug(msg);
    return true;
}

static bool submitHardwarePacket(HardwareMpeg2Decoder *hw, const AVPacket *packet, AVRational timeBase, int64_t packetArrivalNs, int64_t packetReadDurationNs) {
    if (!hw || !hw->active || !packet || packet->size <= 0) {
        if (hw) hw->failureReason = "invalid packet or inactive hardware decoder";
        return false;
    }
    int64_t packetGapNs = 0;
    if (packetArrivalNs > 0) {
        if (hw->lastVideoPacketArrivalNs > 0) {
            const int64_t delta = packetArrivalNs - hw->lastVideoPacketArrivalNs;
            packetGapNs = delta;
            hw->packetArrivalSamples++;
            hw->packetArrivalSumNs += delta;
            if (hw->packetArrivalSamples == 1) {
                hw->packetArrivalMinNs = hw->packetArrivalMaxNs = delta;
            } else {
                hw->packetArrivalMinNs = std::min(hw->packetArrivalMinNs, delta);
                hw->packetArrivalMaxNs = std::max(hw->packetArrivalMaxNs, delta);
            }
            if (delta > 100000000LL) hw->packetGapsOver100ms++;
            if (delta < 5000000LL) hw->packetBurstsUnder5ms++;
        }
        hw->lastVideoPacketArrivalNs = packetArrivalNs;
    }
    if (packetReadDurationNs >= 0) {
        hw->packetReadSamples++;
        hw->packetReadSumNs += packetReadDurationNs;
        hw->packetReadMaxNs = std::max(hw->packetReadMaxNs, packetReadDurationNs);
    }
    drainHardwareDecoder(hw);
    if (!hw->failureReason.empty()) return false;
    const int64_t inputWaitStartNs = monotonicTimeNs();
    ssize_t inputIndex = AMediaCodec_dequeueInputBuffer(hw->codec, 100000);
    const int64_t inputWaitEndNs = monotonicTimeNs();
    if (inputWaitStartNs > 0 && inputWaitEndNs >= inputWaitStartNs) {
        const int64_t waitNs = inputWaitEndNs - inputWaitStartNs;
        hw->inputBufferWaitSamples++;
        hw->inputBufferWaitSumNs += waitNs;
        hw->inputBufferWaitMaxNs = std::max(hw->inputBufferWaitMaxNs, waitNs);
    }
    if (inputIndex < 0) {
        traceEvent("CODEC_INPUT_UNAVAILABLE", AV_NOPTS_VALUE,
            inputIndex, inputWaitEndNs - inputWaitStartNs, packet->size,
            "dequeueInputBuffer returned no input slot");
        hw->failureReason = "dequeueInputBuffer returned " + std::to_string(inputIndex);
        return false;
    }
    size_t capacity = 0;
    uint8_t *input = AMediaCodec_getInputBuffer(hw->codec, static_cast<size_t>(inputIndex), &capacity);
    if (!input) {
        hw->failureReason = "getInputBuffer returned null";
        return false;
    }
    if (static_cast<size_t>(packet->size) > capacity) {
        hw->failureReason = "packet exceeds input buffer: packet=" +
            std::to_string(packet->size) + " capacity=" + std::to_string(capacity);
        return false;
    }
    memcpy(input, packet->data, static_cast<size_t>(packet->size));
    const int64_t rawPtsUs = packet->pts != AV_NOPTS_VALUE
        ? av_rescale_q(packet->pts, timeBase, AVRational{1, 1000000}) : AV_NOPTS_VALUE;
    const int64_t rawDtsUs = packet->dts != AV_NOPTS_VALUE
        ? av_rescale_q(packet->dts, timeBase, AVRational{1, 1000000}) : AV_NOPTS_VALUE;
    hw->inputPacketIndex++;
    if (rawPtsUs != AV_NOPTS_VALUE) {
        if (hw->lastRawInputPtsUs != AV_NOPTS_VALUE) {
            const int64_t delta = rawPtsUs - hw->lastRawInputPtsUs;
            if (delta < 0) hw->rawPtsBackward++;
            if (delta > 100000) hw->rawPtsGaps++;
        }
        hw->lastRawInputPtsUs = rawPtsUs;
    }
    if (rawDtsUs != AV_NOPTS_VALUE) {
        if (hw->lastRawInputDtsUs != AV_NOPTS_VALUE) {
            const int64_t delta = rawDtsUs - hw->lastRawInputDtsUs;
            if (delta < 0) hw->rawDtsBackward++;
            if (delta > 100000) hw->rawDtsGaps++;
        }
        hw->lastRawInputDtsUs = rawDtsUs;
    }
    if (hw->inputPacketIndex <= 16) {
        char detail[256];
        snprintf(detail, sizeof(detail),
            "HW DETAIL channel=%s input_index=%llu pts_us=%lld dts_us=%lld packet_size=%d",
            hw->channelLabel.c_str(),
            static_cast<unsigned long long>(hw->inputPacketIndex),
            static_cast<long long>(rawPtsUs), static_cast<long long>(rawDtsUs), packet->size);
        writeDebug(detail);
    }
    int64_t stamp = packet->pts != AV_NOPTS_VALUE ? packet->pts : packet->dts;
    int64_t ptsUs = stamp != AV_NOPTS_VALUE ? av_rescale_q(stamp, timeBase, AVRational{1, 1000000}) : static_cast<int64_t>(hw->submitted) * 33333;
    if (hw->lastInputPtsUs != AV_NOPTS_VALUE) {
        const int64_t inputDeltaUs = ptsUs - hw->lastInputPtsUs;
        hw->inputPtsSamples++;
        hw->inputPtsSumUs += inputDeltaUs;
        if (hw->inputPtsSamples == 1) {
            hw->inputPtsMinUs = hw->inputPtsMaxUs = inputDeltaUs;        } else {
            hw->inputPtsMinUs = std::min(hw->inputPtsMinUs, inputDeltaUs);
            hw->inputPtsMaxUs = std::max(hw->inputPtsMaxUs, inputDeltaUs);
        }
        if (inputDeltaUs < 0) hw->inputPtsBackward++;
        if (inputDeltaUs > 100000) hw->inputPtsGaps++;
    }
    hw->lastInputPtsUs = ptsUs;
    const int64_t queueStartNs = monotonicTimeNs();
    media_status_t queued = AMediaCodec_queueInputBuffer(hw->codec, static_cast<size_t>(inputIndex), 0, static_cast<size_t>(packet->size), ptsUs, 0);
    const int64_t queueEndNs = monotonicTimeNs();
    if (queueStartNs > 0 && queueEndNs >= queueStartNs) {
        const int64_t queueNs = queueEndNs - queueStartNs;
        hw->inputQueueSamples++;
        hw->inputQueueSumNs += queueNs;
        hw->inputQueueMaxNs = std::max(hw->inputQueueMaxNs, queueNs);
    }
    if (packetArrivalNs > 0 && queueEndNs >= packetArrivalNs) {
        const int64_t elapsedNs = queueEndNs - packetArrivalNs;
        hw->readToQueueSamples++;
        hw->readToQueueSumNs += elapsedNs;
        hw->readToQueueMaxNs = std::max(hw->readToQueueMaxNs, elapsedNs);
    }
    if (queued != AMEDIA_OK) {
        traceEvent("CODEC_INPUT_QUEUE_ERROR", ptsUs,
            static_cast<int64_t>(inputIndex), queued, queueEndNs - queueStartNs,
            "AMediaCodec_queueInputBuffer");
        hw->failureReason = "queueInputBuffer failed: " + std::to_string(queued);
        return false;
    }
    char inputDetail[96];
    snprintf(inputDetail, sizeof(inputDetail),
        "packet=%llu read_ns=%lld gap_ns=%lld key=%d raw_pts_us=%lld raw_dts_us=%lld",
        static_cast<unsigned long long>(hw->inputPacketIndex),
        static_cast<long long>(packetReadDurationNs),
        static_cast<long long>(packetGapNs),
        (packet->flags & AV_PKT_FLAG_KEY) ? 1 : 0,
        static_cast<long long>(rawPtsUs), static_cast<long long>(rawDtsUs));
    traceEvent("VIDEO_INPUT_QUEUED", ptsUs, packet->size,
        inputWaitEndNs - inputWaitStartNs, queueEndNs - queueStartNs, inputDetail);
    if (hw->submitted == 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "HARDWARE FIRST INPUT: packet=%d capacity=%zu pts_us=%lld",
            packet->size, capacity, static_cast<long long>(ptsUs));
        writeDebug(msg);
    }
    hw->submitted++;
    drainHardwareDecoder(hw);
    return hw->failureReason.empty();
}

static void drainDecoder(
    AVCodecContext *decoder,
    AVFilterContext *source,
    AVFilterContext *sink,
    ANativeWindow *window,
    SwsContext **scaleContext,
    AVFrame *decoded,
    AVFrame *filtered
) {
    while (avcodec_receive_frame(decoder, decoded) >= 0) {
        auto drainStart = std::chrono::steady_clock::now();
        playbackMetrics.decoded++;

        if (source && sink) {
            if (av_buffersrc_add_frame_flags(
                    source, decoded, AV_BUFFERSRC_FLAG_KEEP_REF) >= 0) {
                drainFilter(sink, window, scaleContext, filtered);
            }
        } else if (renderFrame(window, decoded, scaleContext)) {
            playbackMetrics.rendered++;
            playbackMetrics.lastRender = std::chrono::steady_clock::now();
        }

        playbackMetrics.decodeDrainMs +=
            std::chrono::duration<double, std::milli>(
                std::chrono::steady_clock::now() - drainStart).count();

        av_frame_unref(decoded);
        if (stopRequested.load()) break;
    }
}

static void writeDebug(const char *message) {
    if (!message ||
        (strncmp(message, "SESSION ", 8) != 0 &&
         strncmp(message, "HW STREAM ", 10) != 0 &&
         strncmp(message, "HW SUMMARY ", 11) != 0 &&
         strncmp(message, "HW DETAIL ", 10) != 0 &&
         strncmp(message, "HW CONFIG ", 10) != 0 &&
         strncmp(message, "TIMING ", 7) != 0 &&
         strncmp(message, "MPEG2 BITSTREAM ", 16) != 0 &&
         strncmp(message, "AUDIO ", 6) != 0)) return;
    static std::atomic<bool> initialized(false);
    const bool firstWrite = !initialized.exchange(true);
    FILE *file = fopen(
        "/data/user/0/com.tablostream.player.alpha/files/diagnostics/native-debug.txt",
        firstWrite ? "w" : "a"
    );
    if (file) {
        fprintf(file, "%s\n", message);
        fflush(file);
        fclose(file);
    }
}

static std::string nativePlayback(
    const std::string &url,
    const std::string &channelLabel,
    ANativeWindow *window,
    JNIEnv *env,
    jint deinterlaceMode,
    jint decoderMode
) {
    AVFormatContext *format = nullptr;
    AVCodecContext *decoder = nullptr;
    AVPacket *packet = nullptr;
    AVFrame *decoded = nullptr;
    AVFrame *filtered = nullptr;
    AVFilterGraph *graph = nullptr;
    AVFilterContext *source = nullptr;
    AVFilterContext *deinterlace = nullptr;
    AVFilterContext *sink = nullptr;
    SwsContext *scale = nullptr;
    AVCodecContext *audioDecoder = nullptr;
    HardwareMpeg2Decoder hardwareDecoder{};
    AVFrame *audioFrame = nullptr;
    SwrContext *audioResampler = nullptr;
    int audioIndex = -1;
    AVStream *audioStream = nullptr;
    int64_t audioClockBasePtsUs = AV_NOPTS_VALUE;
    bool audioFrameLogged = false;
    bool audioOutputReady = false;
    jclass audioOutputClass = nullptr;
    jmethodID audioCreateMethod = nullptr;
    jmethodID audioPlayMethod = nullptr;
    jmethodID audioWriteMethod = nullptr;
    jmethodID audioReleaseMethod = nullptr;
    jmethodID audioHeadMethod = nullptr;
    jmethodID audioDiagnosticsMethod = nullptr;
    std::string report = "Native playback stopped.";

    playbackMetrics = PlaybackMetrics{};
    audioMasterPtsUs.store(AV_NOPTS_VALUE);
    audioMasterSampleNs.store(0);
    playbackMetrics.started = std::chrono::steady_clock::now();
    playbackMetrics.lastReport = playbackMetrics.started;
    hardwareDecoder.channelLabel = channelLabel;
    startTrace(channelLabel.c_str());
    traceEvent("SURFACE_TARGET", AV_NOPTS_VALUE,
        ANativeWindow_getWidth(window), ANativeWindow_getHeight(window),
        ANativeWindow_getFormat(window), "ANativeWindow dimensions and pixel format");
    traceEvent("PLAYBACK_MODES", AV_NOPTS_VALUE,
        decoderMode, deinterlaceMode, android_get_device_api_level(),
        "decoder_mode;deinterlace_mode;android_api");
    {
        char session[256];
        snprintf(session, sizeof(session), "SESSION BEGIN channel=%s", channelLabel.c_str());
        writeDebug(session);
    }
    stopRequested.store(false);

    TimeoutState timeout {
        std::chrono::steady_clock::now() + std::chrono::hours(24)
    };

    format = avformat_alloc_context();
    if (!format) {
        report = "Could not allocate FFmpeg format context.";
        goto cleanup;
    }

    format->interrupt_callback.callback = interruptCallback;
    format->interrupt_callback.opaque = &timeout;

    {
        AVDictionary *options = nullptr;
        av_dict_set(&options, "rw_timeout", "20000000", 0);
        int r = avformat_open_input(&format, url.c_str(), nullptr, &options);
        av_dict_free(&options);
        if (r < 0) {
            char error[AV_ERROR_MAX_STRING_SIZE] = {};
            av_strerror(r, error, sizeof(error));
            report = std::string("Could not open Tablo stream: ") + error;
            goto cleanup;
        }
    }

    if (avformat_find_stream_info(format, nullptr) < 0) {
        report = "Could not read Tablo stream information.";
        goto cleanup;
    }

    __android_log_print(
        ANDROID_LOG_INFO, "TabloFFmpeg",
        "STREAM INVENTORY: %u streams", format->nb_streams
    );

    for (unsigned int i = 0; i < format->nb_streams; ++i) {
        AVStream *item = format->streams[i];
        AVCodecParameters *par = item->codecpar;
        const AVCodec *available = avcodec_find_decoder(par->codec_id);
        const char *type = av_get_media_type_string(par->codec_type);

        __android_log_print(
            ANDROID_LOG_INFO, "TabloFFmpeg",
            "STREAM[%u]: type=%s codec=%s id=%d decoder=%s "
            "sample_rate=%d channels=%d bitrate=%lld time_base=%d/%d",
            i,
            type ? type : "unknown",
            avcodec_get_name(par->codec_id),
            par->codec_id,
            available ? available->name : "UNAVAILABLE",
            par->sample_rate,
            par->ch_layout.nb_channels,
            static_cast<long long>(par->bit_rate),
            item->time_base.num,
            item->time_base.den
        );

        char streamInfo[512];
        snprintf(
            streamInfo, sizeof(streamInfo),
            "STREAM[%u]: type=%s codec=%s id=%d decoder=%s "
            "sample_rate=%d channels=%d bitrate=%lld time_base=%d/%d",
            i,
            type ? type : "unknown",
            avcodec_get_name(par->codec_id),
            par->codec_id,
            available ? available->name : "UNAVAILABLE",
            par->sample_rate,
            par->ch_layout.nb_channels,
            static_cast<long long>(par->bit_rate),
            item->time_base.num,
            item->time_base.den
        );
        writeDebug(streamInfo);
    }

    audioIndex = av_find_best_stream(
        format, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);

    if (audioIndex >= 0) {
        audioStream = format->streams[audioIndex];
        const AVCodec *audioCodec =
            avcodec_find_decoder(audioStream->codecpar->codec_id);

        if (audioCodec) {
            audioDecoder = avcodec_alloc_context3(audioCodec);
            if (audioDecoder &&
                avcodec_parameters_to_context(
                    audioDecoder, audioStream->codecpar) >= 0 &&
                avcodec_open2(audioDecoder, audioCodec, nullptr) >= 0) {
                char info[192];
                snprintf(info, sizeof(info),
                    "AUDIO DECODER READY: %s rate=%d channels=%d",
                    audioCodec->name, audioDecoder->sample_rate,
                    audioDecoder->ch_layout.nb_channels);
                writeDebug(info);
                char audioStreamInfo[192];
                snprintf(audioStreamInfo, sizeof(audioStreamInfo),
                    "%s rate=%d channels=%d bitrate=%lld time_base=%d/%d",
                    audioCodec->name, audioDecoder->sample_rate,
                    audioDecoder->ch_layout.nb_channels,
                    static_cast<long long>(audioStream->codecpar->bit_rate),
                    audioStream->time_base.num, audioStream->time_base.den);
                traceEvent("AUDIO_STREAM_CONFIG", AV_NOPTS_VALUE,
                    audioDecoder->sample_rate, audioDecoder->ch_layout.nb_channels,
                    audioStream->codecpar->bit_rate, audioStreamInfo);

                audioOutputClass = env->FindClass(
                    "com/tablostream/player/NativeAudioOutput");
                if (audioOutputClass) {
                    audioCreateMethod = env->GetStaticMethodID(
                        audioOutputClass, "create", "(I)Z");
                    audioPlayMethod = env->GetStaticMethodID(
                        audioOutputClass, "play", "()V");
                    audioWriteMethod = env->GetStaticMethodID(
                        audioOutputClass, "write", "([BII)I");
                    audioReleaseMethod = env->GetStaticMethodID(
                        audioOutputClass, "release", "()V");
                    audioHeadMethod = env->GetStaticMethodID(
                        audioOutputClass, "playbackHeadPosition", "()I");
                    audioDiagnosticsMethod = env->GetStaticMethodID(
                        audioOutputClass, "diagnostics", "()Ljava/lang/String;");

                    if (audioCreateMethod && audioPlayMethod &&
                        audioWriteMethod && audioReleaseMethod) {
                        audioOutputReady =
                            env->CallStaticBooleanMethod(
                                audioOutputClass,
                                audioCreateMethod, 48000) == JNI_TRUE;
                        if (audioOutputReady) {
                            env->CallStaticVoidMethod(
                                audioOutputClass, audioPlayMethod);
                            writeDebug(
                                "AUDIO OUTPUT READY: stereo 48000 Hz PCM");
                        } else {
                            writeDebug(
                                "AUDIO OUTPUT: AudioTrack creation failed");
                        }
                    } else {
                        writeDebug(
                            "AUDIO OUTPUT: Kotlin method lookup failed");
                    }
                } else {
                    writeDebug(
                        "AUDIO OUTPUT: Kotlin class lookup failed");
                }
            } else {
                writeDebug("AUDIO DECODER: initialization failed");
                avcodec_free_context(&audioDecoder);
            }
        } else {
            writeDebug("AUDIO DECODER: codec unavailable");
        }
    } else {
        writeDebug("AUDIO DECODER: no audio stream found");
    }

    {
        int index = av_find_best_stream(
            format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
        if (index < 0) {
            report = "No video stream was found.";
            goto cleanup;
        }

        AVStream *stream = format->streams[index];
        AVRational guessedFps = av_guess_frame_rate(format, stream, nullptr);
        {
            char streamInfo[384];
            snprintf(streamInfo, sizeof(streamInfo),
                "HW STREAM channel=%s codec=%s width=%d height=%d fps=%.3f "
                "field_order=%d field_order_known=%s time_base=%d/%d bitrate=%lld",
                channelLabel.c_str(), avcodec_get_name(stream->codecpar->codec_id),
                stream->codecpar->width, stream->codecpar->height,
                guessedFps.den ? av_q2d(guessedFps) : 0.0,
                stream->codecpar->field_order,
                stream->codecpar->field_order == AV_FIELD_UNKNOWN ? "no" : "yes",
                stream->time_base.num, stream->time_base.den,
                static_cast<long long>(stream->codecpar->bit_rate));
            writeDebug(streamInfo);
            char traceStreamInfo[160];
            snprintf(traceStreamInfo, sizeof(traceStreamInfo),
                "codec=%s fps=%.3f field_order=%d time_base=%d/%d",
                avcodec_get_name(stream->codecpar->codec_id),
                guessedFps.den ? av_q2d(guessedFps) : 0.0,
                stream->codecpar->field_order,
                stream->time_base.num, stream->time_base.den);
            traceEvent("VIDEO_STREAM_CONFIG", AV_NOPTS_VALUE,
                stream->codecpar->width, stream->codecpar->height,
                stream->codecpar->bit_rate, traceStreamInfo);
        }
        const AVCodec *codec =
            avcodec_find_decoder(stream->codecpar->codec_id);

        if (!codec) {
            report = "The video decoder is unavailable.";
            goto cleanup;
        }

        decoder = avcodec_alloc_context3(codec);
        if (!decoder ||
            avcodec_parameters_to_context(decoder, stream->codecpar) < 0) {
            report = "Could not initialize the video decoder.";
            goto cleanup;
        }

        // Request four-way MPEG-2 slice threading.
        decoder->thread_count = 4;
        decoder->thread_type = FF_THREAD_SLICE;

        if (avcodec_open2(decoder, codec, nullptr) < 0) {
            report = "Could not initialize the video decoder.";
            goto cleanup;
        }

        __android_log_print(
            ANDROID_LOG_INFO, "TabloFFmpeg",
            "DECODER: name=%s codec_id=%d threads=%d thread_type=0x%x active_type=0x%x",
            codec->name, decoder->codec_id, decoder->thread_count,
            decoder->thread_type, decoder->active_thread_type
        );
        char decoderInfo[256];
        snprintf(decoderInfo, sizeof(decoderInfo),
            "DECODER: name=%s id=%d threads=%d thread_type=0x%x active_type=0x%x capabilities=0x%x",
            codec->name, decoder->codec_id, decoder->thread_count,
            decoder->thread_type, decoder->active_thread_type,
            codec->capabilities);
        writeDebug(decoderInfo);

        bool useHardwareDecoder = false;
        const bool hardwareOnly = decoderMode == 2;
        if (decoderMode >= 1 && stream->codecpar->codec_id == AV_CODEC_ID_MPEG2VIDEO) {
            const float hardwareFrameRate = guessedFps.num > 0 && guessedFps.den > 0
                ? static_cast<float>(av_q2d(guessedFps)) : 0.0f;
            useHardwareDecoder = startHardwareDecoder(
                &hardwareDecoder, window, decoder->width, decoder->height,
                hardwareFrameRate);
            if (useHardwareDecoder) {
                writeDebug("HARDWARE MPEG-2 DECODER READY");
            } else {
                std::string failure = "HARDWARE MPEG-2 INITIALIZATION FAILED: " + hardwareDecoder.failureReason;
                writeDebug(failure.c_str());
                if (hardwareOnly) {
                    report = failure;
                    goto cleanup;
                }
            }
        } else if (hardwareOnly) {
            report = "HARDWARE-ONLY TEST FAILED: stream is not MPEG-2 video.";
            writeDebug(report.c_str());
            goto cleanup;
        }

        if ((deinterlaceMode == 0 || deinterlaceMode == 2 || deinterlaceMode == 4) && !useHardwareDecoder) {
            graph = avfilter_graph_alloc();
            if (!graph) {
                report = "Could not allocate the deinterlacing filter.";
                goto cleanup;
            }

            AVRational fps = av_guess_frame_rate(format, stream, nullptr);
            AVRational sar = stream->sample_aspect_ratio.num
                ? stream->sample_aspect_ratio : AVRational{1, 1};

            char args[512];
            std::snprintf(
                args, sizeof(args),
                "video_size=%dx%d:pix_fmt=%d:time_base=%d/%d:"
                "pixel_aspect=%d/%d:frame_rate=%d/%d",
                decoder->width, decoder->height, decoder->pix_fmt,
                stream->time_base.num, stream->time_base.den,
                sar.num, sar.den,
                fps.num ? fps.num : 30000, fps.den ? fps.den : 1001
            );

            if (avfilter_graph_create_filter(
                    &source, avfilter_get_by_name("buffer"),
                    "input", args, nullptr, graph) < 0 ||
                avfilter_graph_create_filter(
                    &deinterlace, avfilter_get_by_name(deinterlaceMode == 4 ? "bwdif" : "yadif"),
                    deinterlaceMode == 4 ? "bwdif" : "yadif",
                    deinterlaceMode == 4
                        ? "mode=send_field:parity=auto:deint=interlaced"
                        : deinterlaceMode == 2
                            ? "mode=send_frame:parity=auto:deint=all"
                            : "mode=send_frame:parity=auto:deint=interlaced",
                    nullptr, graph) < 0 ||
                avfilter_graph_create_filter(
                    &sink, avfilter_get_by_name("buffersink"),
                    "output", nullptr, nullptr, graph) < 0) {
                report = "Could not create the FFmpeg deinterlacing filter.";
                goto cleanup;
            }

            if (avfilter_link(source, 0, deinterlace, 0) < 0 ||
                avfilter_link(deinterlace, 0, sink, 0) < 0 ||
                avfilter_graph_config(graph, nullptr) < 0) {
                report = "Could not configure FFmpeg deinterlacing.";
                goto cleanup;
            }

            __android_log_print(
                ANDROID_LOG_INFO, "TabloFFmpeg",
                "FILTER GRAPH: threads=%d thread_type=0x%x",
                graph->nb_threads, graph->thread_type
            );
            char filterInfo[160];
            snprintf(filterInfo, sizeof(filterInfo),
                "FILTER GRAPH: %s threads=%d thread_type=0x%x",
                deinterlaceMode == 4 ? "BWDIF send_field (59.94 fps)" : "YADIF",
                graph->nb_threads, graph->thread_type);
            writeDebug(filterInfo);
        } else {
            writeDebug(deinterlaceMode == 1
                ? "FILTER GRAPH: bypassed (deinterlacing OFF)"
                : deinterlaceMode == 3
                    ? "FILTER GRAPH: bypassed (Decoder mode; native decoder output)"
                    : deinterlaceMode == 4
                        ? "FILTER GRAPH: BWDIF unavailable on hardware-decoder path"
                        : "FILTER GRAPH: bypassed (hardware decoder active)");
        }

        packet = av_packet_alloc();
        decoded = av_frame_alloc();
        filtered = av_frame_alloc();
        audioFrame = audioDecoder ? av_frame_alloc() : nullptr;

        if (!packet || !decoded || !filtered ||
            (audioDecoder && !audioFrame)) {
            report = "Could not allocate video frame buffers.";
            goto cleanup;
        }

        report = useHardwareDecoder
            ? std::string("Playing with Android hardware MPEG-2 decoder; FFmpeg audio")
            : std::string("Playing native FFmpeg video: ") +
            avcodec_get_name(codec->id) + " " +
            std::to_string(decoder->width) + "x" +
            std::to_string(decoder->height) +
            (deinterlaceMode == 1 ? " | Deinterlacing OFF" :
             deinterlaceMode == 2 ? " | YADIF (all frames)" :
             deinterlaceMode == 3 ? " | Decoder output (no FFmpeg deinterlacing)" :
             deinterlaceMode == 4 ? " | BWDIF send_field (59.94 fps; interlaced only)" :
                                    " | Automatic (interlaced only)");

        while (!stopRequested.load()) {
            const int64_t packetReadStartNs = monotonicTimeNs();
            int r = av_read_frame(format, packet);
            const int64_t packetArrivalNs = monotonicTimeNs();
            const int64_t packetReadDurationNs =
                packetReadStartNs > 0 && packetArrivalNs >= packetReadStartNs
                    ? packetArrivalNs - packetReadStartNs : -1;
            if (r < 0) {
                traceEvent("DEMUX_READ_END", AV_NOPTS_VALUE, r,
                    packetReadDurationNs, 0, "av_read_frame returned end/error");
                break;
            }

            const AVStream *packetStream = format->streams[packet->stream_index];
            const int64_t packetPtsUs = packet->pts != AV_NOPTS_VALUE
                ? av_rescale_q(packet->pts, packetStream->time_base, AVRational{1, 1000000})
                : AV_NOPTS_VALUE;
            const int64_t packetDtsUs = packet->dts != AV_NOPTS_VALUE
                ? av_rescale_q(packet->dts, packetStream->time_base, AVRational{1, 1000000})
                : AV_NOPTS_VALUE;
            char packetDetail[192];
            snprintf(packetDetail, sizeof(packetDetail),
                "stream=%d pts_us=%lld dts_us=%lld flags=0x%x duration=%lld",
                packet->stream_index,
                static_cast<long long>(packetPtsUs),
                static_cast<long long>(packetDtsUs),
                packet->flags,
                static_cast<long long>(packet->duration));
            traceEvent(packet->stream_index == index ? "VIDEO_DEMUX_PACKET" :
                (packet->stream_index == audioIndex ? "AUDIO_DEMUX_PACKET" : "OTHER_DEMUX_PACKET"),
                packetPtsUs, packet->size, packetReadDurationNs,
                packetArrivalNs, packetDetail);

            if (packet->stream_index == index) {
                inspectMpeg2Packet(&hardwareDecoder.streamInspector, packet->data,
                                   static_cast<size_t>(packet->size), channelLabel.c_str());
                if (useHardwareDecoder && !submitHardwarePacket(&hardwareDecoder, packet, stream->time_base, packetArrivalNs, packetReadDurationNs)) {
                    std::string failure = "HARDWARE MPEG-2 DECODING FAILED: " +
                        (hardwareDecoder.failureReason.empty() ? "unknown MediaCodec failure" : hardwareDecoder.failureReason);
                    writeDebug(failure.c_str());
                    if (hardwareOnly) {
                        report = failure + " | submitted=" +
                            std::to_string(hardwareDecoder.submitted) +
                            " output_frames=" + std::to_string(hardwareDecoder.rendered);
                        stopHardwareDecoder(&hardwareDecoder);
                        break;
                    }
                    writeDebug("HARDWARE DECODER: switching to FFmpeg software decoder");
                    stopHardwareDecoder(&hardwareDecoder);
                    useHardwareDecoder = false;
                }
                if (useHardwareDecoder) {
                    const auto hardwareElapsed = std::chrono::steady_clock::now() - hardwareDecoder.started;
                    if (hardwareOnly && hardwareDecoder.rendered == 0 &&
                        hardwareDecoder.submitted >= 30 &&
                        hardwareElapsed >= std::chrono::seconds(8)) {
                        report = "HARDWARE MPEG-2 TIMEOUT: no output frames after " +
                            std::to_string(hardwareDecoder.submitted) +
                            " input packets (" +
                            std::to_string(std::chrono::duration_cast<std::chrono::seconds>(hardwareElapsed).count()) +
                            " seconds).";
                        writeDebug(report.c_str());
                        break;
                    }
                    static auto lastHardwareReport = std::chrono::steady_clock::time_point{};
                    auto now = std::chrono::steady_clock::now();
                    if (lastHardwareReport.time_since_epoch().count() == 0 ||
                        now - lastHardwareReport >= std::chrono::seconds(3)) {
                        char hwInfo[192];
                        snprintf(hwInfo, sizeof(hwInfo),
                            "HARDWARE MPEG-2: input_packets=%llu output_frames=%llu",
                            static_cast<unsigned long long>(hardwareDecoder.submitted),
                            static_cast<unsigned long long>(hardwareDecoder.rendered));
                        writeDebug(hwInfo);
                        lastHardwareReport = now;
                    }
                }
                if (!useHardwareDecoder) {
                r = avcodec_send_packet(decoder, packet);
                if (r >= 0) {
                    drainDecoder(
                        decoder, source, sink, window, &scale,
                        decoded, filtered);
                }
                }
            } else if (packet->stream_index == audioIndex &&
                       audioDecoder && audioFrame) {
                const int64_t audioPtsUs = packet->pts != AV_NOPTS_VALUE
                    ? av_rescale_q(packet->pts, format->streams[audioIndex]->time_base,
                                   AVRational{1, 1000000}) : AV_NOPTS_VALUE;
                const int64_t audioGapNs = hardwareDecoder.lastAudioPacketArrivalNs > 0
                    ? packetArrivalNs - hardwareDecoder.lastAudioPacketArrivalNs : 0;
                hardwareDecoder.lastAudioPacketArrivalNs = packetArrivalNs;
                traceEvent("AUDIO_DEMUX_PACKET", audioPtsUs,
                    packet->size, packetReadDurationNs, audioGapNs,
                    "audio stream packet");
                r = avcodec_send_packet(audioDecoder, packet);
                if (r >= 0) {                    while (avcodec_receive_frame(
                               audioDecoder, audioFrame) >= 0) {
                        if (audioClockBasePtsUs == AV_NOPTS_VALUE &&
                            audioFrame->best_effort_timestamp != AV_NOPTS_VALUE &&
                            audioStream) {
                            audioClockBasePtsUs = av_rescale_q(
                                audioFrame->best_effort_timestamp,
                                audioStream->time_base, AV_TIME_BASE_Q);
                            char clockInfo[160];
                            snprintf(clockInfo, sizeof(clockInfo),
                                "AUDIO MASTER CLOCK BASE pts_us=%lld",
                                static_cast<long long>(audioClockBasePtsUs));
                            writeDebug(clockInfo);
                            traceEvent("AUDIO_MASTER_BASE", audioClockBasePtsUs,
                                audioIndex, audioStream->time_base.num,
                                audioStream->time_base.den, "AudioTrack master PTS origin");
                        }
                        if (!audioFrameLogged) {
                            char info[192];
                            snprintf(info, sizeof(info),
                                "AUDIO DECODED: rate=%d channels=%d "
                                "format=%d samples=%d",
                                audioFrame->sample_rate,
                                audioFrame->ch_layout.nb_channels,
                                audioFrame->format,
                                audioFrame->nb_samples);
                            writeDebug(info);
                            audioFrameLogged = true;
                        }

                        if (audioOutputReady && !audioResampler) {
                            AVChannelLayout outputLayout = {};
                            av_channel_layout_default(&outputLayout, 2);
                            const AVChannelLayout *inputLayout =
                                audioFrame->ch_layout.nb_channels > 0
                                    ? &audioFrame->ch_layout
                                    : &audioDecoder->ch_layout;
                            int inputRate = audioFrame->sample_rate > 0
                                ? audioFrame->sample_rate
                                : audioDecoder->sample_rate;

                            int setupResult = swr_alloc_set_opts2(
                                &audioResampler,
                                &outputLayout, AV_SAMPLE_FMT_S16, 48000,
                                inputLayout,
                                static_cast<AVSampleFormat>(
                                    audioFrame->format),
                                inputRate, 0, nullptr);
                            av_channel_layout_uninit(&outputLayout);

                            if (setupResult >= 0 && audioResampler &&
                                swr_init(audioResampler) >= 0) {
                                writeDebug(
                                    "AUDIO RESAMPLER READY: 5.1 to stereo");
                            } else {
                                writeDebug(
                                    "AUDIO RESAMPLER: initialization failed");
                                swr_free(&audioResampler);
                            }
                        }

                        if (audioOutputReady && audioResampler) {
                            int inputRate = audioFrame->sample_rate > 0
                                ? audioFrame->sample_rate
                                : audioDecoder->sample_rate;
                            int64_t delay = swr_get_delay(
                                audioResampler, inputRate);
                            int capacity = static_cast<int>(av_rescale_rnd(
                                delay + audioFrame->nb_samples,
                                48000, inputRate, AV_ROUND_UP));

                            if (capacity > 0 && capacity <= 32768) {
                                std::vector<uint8_t> pcm(
                                    static_cast<size_t>(capacity) * 4);
                                uint8_t *outputPlanes[1] = {pcm.data()};
                                int converted = swr_convert(
                                    audioResampler, outputPlanes, capacity,
                                    audioFrame->extended_data,
                                    audioFrame->nb_samples);

                                if (converted > 0) {
                                    jint byteCount = converted * 4;
                                    jbyteArray bytes = env->NewByteArray(
                                        byteCount);
                                    if (bytes) {
                                        env->SetByteArrayRegion(
                                            bytes, 0, byteCount,
                                            reinterpret_cast<const jbyte *>(
                                                pcm.data()));
                                        jint offset = 0;
                                        while (offset < byteCount &&
                                               !stopRequested.load()) {
                                            jint written =
                                                env->CallStaticIntMethod(
                                                    audioOutputClass,
                                                    audioWriteMethod,
                                                    bytes, offset,
                                                    byteCount - offset);
                                            if (written <= 0) break;
                                            offset += written;
                                        }
                                        env->DeleteLocalRef(bytes);
                                    }
                                }
                            }
                        }

                        traceEvent("AUDIO_DECODED_FRAME",
                            audioFrame->best_effort_timestamp != AV_NOPTS_VALUE && audioStream
                                ? av_rescale_q(audioFrame->best_effort_timestamp,
                                    audioStream->time_base, AVRational{1, 1000000})
                                : AV_NOPTS_VALUE,
                            audioFrame->nb_samples, audioFrame->sample_rate,
                            audioFrame->ch_layout.nb_channels, "FFmpeg audio decoder output");

                        if (audioOutputReady && audioHeadMethod) {
                            static auto lastAudioClockQuery =
                                std::chrono::steady_clock::time_point{};
                            auto clockNow = std::chrono::steady_clock::now();

                            if (lastAudioClockQuery.time_since_epoch().count() == 0 ||
                                clockNow - lastAudioClockQuery >=
                                    std::chrono::milliseconds(20)) {
                                jint head = env->CallStaticIntMethod(
                                    audioOutputClass, audioHeadMethod);
                                playbackMetrics.audioHeadMs =
                                    static_cast<uint32_t>(head) *
                                    1000.0 / 48000.0;
                                if (audioClockBasePtsUs != AV_NOPTS_VALUE) {
                                    const int64_t playedUs =
                                        static_cast<int64_t>(static_cast<uint32_t>(head)) *
                                        1000000LL / 48000LL;
                                    audioMasterPtsUs.store(
                                        audioClockBasePtsUs + playedUs);
                                    audioMasterSampleNs.store(monotonicTimeNs());
                                    traceEvent("AUDIO_CLOCK_SAMPLE",
                                        audioClockBasePtsUs + playedUs,
                                        static_cast<uint32_t>(head),
                                        audioMasterSampleNs.load(), 0,
                                        "AudioTrack playback-head master clock");
                                }
                                lastAudioClockQuery = clockNow;
                            }
                            static auto lastAudioDiagnostics = std::chrono::steady_clock::time_point{};
                            if (audioDiagnosticsMethod &&
                                (lastAudioDiagnostics.time_since_epoch().count() == 0 ||
                                 clockNow - lastAudioDiagnostics >= std::chrono::milliseconds(250))) {
                                jstring snapshot = static_cast<jstring>(
                                    env->CallStaticObjectMethod(audioOutputClass, audioDiagnosticsMethod));
                                if (snapshot) {
                                    // NativeAudioOutput.diagnostics() emits AUDIO_STATE
                                    // directly to the asynchronous event trace.
                                    env->DeleteLocalRef(snapshot);
                                }
                                lastAudioDiagnostics = clockNow;
                            }
                        }

                        av_frame_unref(audioFrame);
                    }
                }
            }
            av_packet_unref(packet);
        }
    }

cleanup:
    audioMasterPtsUs.store(AV_NOPTS_VALUE);
    audioMasterSampleNs.store(0);
    {
        char session[256];
        snprintf(session, sizeof(session),
            "SESSION END channel=%s input_packets=%llu output_frames=%llu",
            channelLabel.c_str(),
            static_cast<unsigned long long>(hardwareDecoder.submitted),
            static_cast<unsigned long long>(hardwareDecoder.rendered));
        writeDebug(session);
    }
    stopHardwareDecoder(&hardwareDecoder);
    if (audioOutputClass && audioReleaseMethod) {
        env->CallStaticVoidMethod(
            audioOutputClass, audioReleaseMethod);
    }
    if (audioOutputClass) env->DeleteLocalRef(audioOutputClass);
    traceEvent("SESSION_END", AV_NOPTS_VALUE,
        static_cast<int64_t>(hardwareDecoder.submitted),
        static_cast<int64_t>(hardwareDecoder.rendered), 0, channelLabel.c_str());
    stopTrace();
    swr_free(&audioResampler);
    stopRequested.store(false);
    av_frame_free(&audioFrame);
    avcodec_free_context(&audioDecoder);
    if (scale) sws_freeContext(scale);
    av_packet_free(&packet);
    av_frame_free(&decoded);
    av_frame_free(&filtered);
    avcodec_free_context(&decoder);
    if (graph) avfilter_graph_free(&graph);
    avformat_close_input(&format);
    return report;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_tablostream_player_NativeFfmpeg_traceEvent(
    JNIEnv *env, jobject, jstring eventName, jlong ptsUs,
    jlong a, jlong b, jlong c, jstring detail
) {
    const char *eventChars = eventName ? env->GetStringUTFChars(eventName, nullptr) : nullptr;
    const char *detailChars = detail ? env->GetStringUTFChars(detail, nullptr) : nullptr;
    traceEvent(eventChars ? eventChars : "AUDIO_EVENT",
        static_cast<int64_t>(ptsUs), static_cast<int64_t>(a),
        static_cast<int64_t>(b), static_cast<int64_t>(c), detailChars);
    if (eventChars) env->ReleaseStringUTFChars(eventName, eventChars);
    if (detailChars) env->ReleaseStringUTFChars(detail, detailChars);
}

JNIEXPORT jstring JNICALL
Java_com_tablostream_player_NativeFfmpeg_versionReport(
        JNIEnv *env, jobject) {

    char report[1024];

    std::snprintf(report, sizeof(report),
        "Native FFmpeg JNI loaded successfully\n\n"
        "Architecture: ARMv7 NEON\n"
        "avcodec:  %d\n"
        "avformat: %d\n"
        "avfilter: %d\n"
        "avutil:   %d\n"
        "swscale:  %d\n\n"
        "MPEG-2 decoder: %s\n"
        "BWDIF filter:   %s\n"
        "YADIF filter:   %s",
        AV_VERSION_MAJOR(avcodec_version()),
        AV_VERSION_MAJOR(avformat_version()),
        AV_VERSION_MAJOR(avfilter_version()),
        AV_VERSION_MAJOR(avutil_version()),
        AV_VERSION_MAJOR(swscale_version()),
        avcodec_find_decoder(AV_CODEC_ID_MPEG2VIDEO) ? "available" : "NOT FOUND",
        avfilter_get_by_name("bwdif") ? "available" : "NOT FOUND",
        avfilter_get_by_name("yadif") ? "available" : "NOT FOUND"
    );

    return env->NewStringUTF(report);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_tablostream_player_NativeFfmpeg_decodeTest(
        JNIEnv *env, jobject, jstring playlistUrl, jint maxFrames) {

    const char *urlChars = env->GetStringUTFChars(playlistUrl, nullptr);
    if (!urlChars) return env->NewStringUTF("Could not read playlist URL.");

    std::string url(urlChars);
    env->ReleaseStringUTFChars(playlistUrl, urlChars);

    AVFormatContext *format = nullptr;
    AVCodecContext *decoderContext = nullptr;
    AVPacket *packet = nullptr;
    AVFrame *frame = nullptr;
    AVDictionary *options = nullptr;

    int videoIndex = -1;
    int decodedFrames = 0;
    int result = 0;
    int lastError = 0;
    char report[2048] = {};
    char errorText[AV_ERROR_MAX_STRING_SIZE] = {};

    TimeoutState timeout {
        std::chrono::steady_clock::now() + std::chrono::seconds(25)
    };

    avformat_network_init();

    format = avformat_alloc_context();
    if (!format) {
        std::snprintf(report, sizeof(report), "FFmpeg could not allocate a format context.");
        goto cleanup;
    }

    format->interrupt_callback.callback = interruptCallback;
    format->interrupt_callback.opaque = &timeout;

    av_dict_set(&options, "rw_timeout", "20000000", 0);

    result = avformat_open_input(&format, url.c_str(), nullptr, &options);
    av_dict_free(&options);

    if (result < 0) {
        av_strerror(result, errorText, sizeof(errorText));
        std::snprintf(report, sizeof(report),
            "NATIVE STREAM TEST FAILED\n\n"
            "FFmpeg could not open the Tablo playlist.\n"
            "Error: %s (%d)", errorText, result);
        goto cleanup;
    }

    result = avformat_find_stream_info(format, nullptr);
    if (result < 0) {
        av_strerror(result, errorText, sizeof(errorText));
        std::snprintf(report, sizeof(report),
            "STREAM OPENED, BUT STREAM INFO FAILED\n\nError: %s", errorText);
        goto cleanup;
    }

    videoIndex = av_find_best_stream(
        format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);

    if (videoIndex < 0) {
        std::snprintf(report, sizeof(report),
            "Playlist opened, but FFmpeg found no video stream.");
        goto cleanup;
    }

    {
        AVStream *stream = format->streams[videoIndex];
        const AVCodec *codec = avcodec_find_decoder(stream->codecpar->codec_id);

        if (!codec) {
            std::snprintf(report, sizeof(report),
                "Video stream found, but its decoder is unavailable.");
            goto cleanup;
        }

        decoderContext = avcodec_alloc_context3(codec);
        if (!decoderContext) {
            std::snprintf(report, sizeof(report),
                "Could not allocate MPEG-2 decoder context.");
            goto cleanup;
        }

        result = avcodec_parameters_to_context(
            decoderContext, stream->codecpar);

        if (result < 0 || avcodec_open2(decoderContext, codec, nullptr) < 0) {
            std::snprintf(report, sizeof(report),
                "Video decoder was found but could not be opened.");
            goto cleanup;
        }

        packet = av_packet_alloc();
        frame = av_frame_alloc();

        if (!packet || !frame) {
            std::snprintf(report, sizeof(report),
                "Could not allocate video packet/frame buffers.");
            goto cleanup;
        }

        const int frameLimit = maxFrames > 0 ? maxFrames : 12;

        while (decodedFrames < frameLimit &&
               std::chrono::steady_clock::now() < timeout.deadline) {

            result = av_read_frame(format, packet);
            if (result < 0) {
                lastError = result;
                break;
            }

            if (packet->stream_index == videoIndex) {
                result = avcodec_send_packet(decoderContext, packet);

                if (result >= 0) {
                    while (decodedFrames < frameLimit) {
                        result = avcodec_receive_frame(decoderContext, frame);

                        if (result == AVERROR(EAGAIN) || result == AVERROR_EOF)
                            break;

                        if (result < 0) {
                            lastError = result;
                            break;
                        }

                        decodedFrames++;
                        av_frame_unref(frame);
                    }
                } else if (result != AVERROR(EAGAIN)) {
                    lastError = result;
                }
            }

            av_packet_unref(packet);

            if (lastError < 0) break;
        }

        AVRational fps = av_guess_frame_rate(format, stream, nullptr);
        const char *codecName = avcodec_get_name(stream->codecpar->codec_id);

        if (decodedFrames > 0) {
            std::snprintf(report, sizeof(report),
                "NATIVE FFMPEG DECODE SUCCESS!\n\n"
                "Stream opened: YES\n"
                "Video codec: %s\n"
                "Resolution: %d x %d\n"
                "Frame rate: %.3f fps\n"
                "Decoded frames: %d\n"
                "Field order: %d\n\n"
                "FFmpeg successfully decoded real Tablo video frames.\n"
                "Next: native deinterlacing and Android display.",
                codecName,
                stream->codecpar->width,
                stream->codecpar->height,
                fps.den ? av_q2d(fps) : 0.0,
                decodedFrames,
                stream->codecpar->field_order);
        } else {
            if (lastError < 0)
                av_strerror(lastError, errorText, sizeof(errorText));

            std::snprintf(report, sizeof(report),
                "STREAM OPENED, BUT NO VIDEO FRAMES DECODED\n\n"
                "Video codec: %s\n"
                "Resolution: %d x %d\n"
                "Error: %s\n"
                "We need to investigate the stream/decode path.",
                codecName,
                stream->codecpar->width,
                stream->codecpar->height,
                lastError < 0 ? errorText : "No frames received before timeout/end.");
        }
    }

cleanup:
    av_dict_free(&options);
    av_packet_free(&packet);
    av_frame_free(&frame);
    avcodec_free_context(&decoderContext);
    avformat_close_input(&format);

    return env->NewStringUTF(report);
}


extern "C"
JNIEXPORT jstring JNICALL
Java_com_tablostream_player_NativeFfmpeg_play(
    JNIEnv *env, jobject, jstring playlistUrl, jstring channelName, jobject surface,
    jint deinterlaceMode, jint decoderMode
) {
    __android_log_print(
        ANDROID_LOG_INFO, "TabloFFmpeg",
        "JNI PLAY: native playback function entered"
    );

    const char *chars = env->GetStringUTFChars(playlistUrl, nullptr);
    if (!chars) return env->NewStringUTF("Could not read playlist URL.");

    std::string url(chars);
    env->ReleaseStringUTFChars(playlistUrl, chars);

    const char *channelChars = env->GetStringUTFChars(channelName, nullptr);
    std::string channelLabel = channelChars ? channelChars : "UNKNOWN";
    if (channelChars) env->ReleaseStringUTFChars(channelName, channelChars);

    ANativeWindow *window = ANativeWindow_fromSurface(env, surface);
    if (!window) return env->NewStringUTF("Could not access Android video surface.");

    std::string result = nativePlayback(url, channelLabel, window, env, deinterlaceMode, decoderMode);
    ANativeWindow_release(window);
    return env->NewStringUTF(result.c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_com_tablostream_player_NativeFfmpeg_stopPlayback(
    JNIEnv *, jobject
) {
    stopRequested.store(true);
}