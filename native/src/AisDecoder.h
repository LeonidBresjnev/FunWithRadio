#ifndef RADIO_AIS_DECODER_H
#define RADIO_AIS_DECODER_H

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <deque>
#include <iomanip>
#include <iostream>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

struct AisPositionReport {
    int msgType{0};
    int repeatIndicator{0};
    uint32_t mmsi{0};
    int aisVersion{0};
    uint32_t imoNumber{0};
    std::string callSign;
    std::string vesselName;
    int shipType{0};
    int dimensionBow{0};
    int dimensionStern{0};
    int dimensionPort{0};
    int dimensionStarboard{0};
    int epfdFixType{0};
    int etaMonth{0};
    int etaDay{0};
    int etaHour{0};
    int etaMinute{0};
    int draught{0};
    std::string destination;
    int dte{0};
    int spare{0};

    bool hasPosition{false};
    int navStatus{-1};
    double latitude{0.0};
    double longitude{0.0};
    double speedKnots{0.0};
    double courseDegrees{0.0};
};

class AisDecoder {
public:
    explicit AisDecoder(int sampleRate = 48000)
        : sampleRate_(sampleRate),
          samplesPerBit_(static_cast<double>(sampleRate) / 9600.0),
          phaseCount_(std::max(1, static_cast<int>(std::lround(static_cast<double>(sampleRate) / 9600.0)))),
          dcWindowSize_(std::max(10, static_cast<int>(std::lround(static_cast<double>(sampleRate) / 9600.0 * 10.0)))) {
        initBasebandFilter();
        phaseStreams_.resize(static_cast<size_t>(phaseCount_));
        dcWindow_.assign(static_cast<size_t>(dcWindowSize_), 0.0f);
    }

    // Feed instantaneous FM frequency (in Hz or normalized units) at sampleRate_ (default 48 kHz).
    void processSample(float sample) {
        // 1. Linear-phase GMSK baseband low-pass FIR (~5.2 kHz) to reject FM triangular noise
        firBuffer_[firPos_] = sample;
        float filtered = 0.0f;
        size_t idx = firPos_;
        for (size_t k = 0; k < kBasebandFirTaps; ++k) {
            filtered += firTaps_[k] * firBuffer_[idx];
            idx = (idx == 0) ? (kBasebandFirTaps - 1) : (idx - 1);
        }
        firPos_ = (firPos_ + 1) % kBasebandFirTaps;

        // 2. Fast 10-bit sliding-window midpoint DC slicer.
        // Tracks arbitrary RTL-SDR crystal PPM offsets (up to several kHz) within < 1.1 ms
        // (less than half of the 24-bit AIS preamble) without drooping during 0x7E flags.
        dcWindow_[dcWindowPos_] = filtered;
        dcWindowPos_ = (dcWindowPos_ + 1) % dcWindow_.size();
        if (dcWindowFill_ < dcWindow_.size()) {
            dcWindowFill_++;
        }

        // Discard single-sample outlier at each extreme (use 2nd-min and 2nd-max)
        float max1 = -1e30f, max2 = -1e30f;
        float min1 = 1e30f, min2 = 1e30f;
        for (size_t i = 0; i < dcWindowFill_; ++i) {
            const float v = dcWindow_[i];
            if (v > max1) {
                max2 = max1;
                max1 = v;
            } else if (v > max2) {
                max2 = v;
            }
            if (v < min1) {
                min2 = min1;
                min1 = v;
            } else if (v < min2) {
                min2 = v;
            }
        }
        const float dcEstimate = (dcWindowFill_ >= 4) ? (0.5f * (max2 + min2)) : (0.5f * (max1 + min1));
        const float acSample = filtered - dcEstimate;
        const int rawBit = (acSample > 0.0f) ? 1 : 0;

        // 3a. Multi-phase parallel symbol sampler bank (5 fixed phases at 48 kSPS = 5 samples/bit)
        const size_t phaseIdx = static_cast<size_t>(sampleCount_ % static_cast<uint64_t>(phaseCount_));
        processBitForStream(rawBit, phaseStreams_[phaseIdx]);

        // 3b. Damped zero-crossing PLL symbol sampler (tracks clock drift on long Type 5 bursts)
        if ((lastAcSample_ < 0.0f && acSample >= 0.0f) || (lastAcSample_ >= 0.0f && acSample < 0.0f)) {
            const double targetPhase = samplesPerBit_ * 0.5;
            pllPhase_ += 0.25 * (targetPhase - pllPhase_);
        }
        lastAcSample_ = acSample;

        pllPhase_ -= 1.0;
        if (pllPhase_ <= 0.0) {
            pllPhase_ += samplesPerBit_;
            processBitForStream(rawBit, pllStream_);
        }

        sampleCount_++;
    }

    // Direct entry point for testing HDLC wire bits (already NRZI-decoded and bit-destuffed)
    bool processDestuffedFrameForTest(const std::vector<int>& wireBits) {
        return processFrame(wireBits);
    }

    // Strict ITU-R M.1371 / ISO 13239 HDLC CRC-16 check (reflected poly 0x8408, init 0xFFFF, residue 0xF0B8)
    static bool checkCrc16(const std::vector<int>& wireBits) {
        if (wireBits.size() < 88 || wireBits.size() > 1040 || (wireBits.size() % 8) != 0) {
            return false;
        }
        uint16_t crc = 0xFFFF;
        for (int bit : wireBits) {
            const bool xorFlag = ((crc ^ (bit & 1)) & 1) != 0;
            crc >>= 1;
            if (xorFlag) crc ^= 0x8408;
        }
        return crc == 0xF0B8;
    }

    // Convert HDLC wire bits (LSB-first per byte) to AIS logical payload bits (MSB-first per byte)
    static std::vector<int> wireBitsToPayloadBits(const std::vector<int>& wireBits) {
        if (wireBits.size() <= 16) return {};
        const size_t payloadBitCount = wireBits.size() - 16;
        std::vector<int> payloadBits(payloadBitCount, 0);
        for (size_t byteStart = 0; byteStart + 8 <= payloadBitCount; byteStart += 8) {
            for (size_t b = 0; b < 8; ++b) {
                payloadBits[byteStart + b] = wireBits[byteStart + (7 - b)] & 1;
            }
        }
        return payloadBits;
    }

    void setChannelLabel(const std::string& label) {
        std::lock_guard<std::mutex> lock(mutex_);
        channelLabel_ = label;
    }

    std::string channelLabel() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return channelLabel_;
    }

    bool popPendingReport(std::string& out) const {
        std::lock_guard<std::mutex> lock(mutex_);
        if (pendingReports_.empty()) return false;
        out = pendingReports_.front();
        pendingReports_.pop_front();
        lastFormattedReport_ = out;
        return true;
    }

    std::string formattedReport() const {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!pendingReports_.empty()) {
            lastFormattedReport_ = pendingReports_.front();
            pendingReports_.pop_front();
        }
        return lastFormattedReport_;
    }

    uint64_t decodedPacketCount() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return decodedPacketCount_;
    }

    void reset() {
        std::lock_guard<std::mutex> lock(mutex_);
        firBuffer_.fill(0.0f);
        firPos_ = 0;
        std::fill(dcWindow_.begin(), dcWindow_.end(), 0.0f);
        dcWindowPos_ = 0;
        dcWindowFill_ = 0;
        lastAcSample_ = 0.0f;
        pllPhase_ = samplesPerBit_ * 0.5;
        sampleCount_ = 0;
        lastDecodedSample_ = 0;
        lastDecodedWireBits_.clear();
        for (auto& stream : phaseStreams_) {
            stream.reset();
        }
        pllStream_.reset();
        pendingReports_.clear();
        lastFormattedReport_.clear();
    }

private:
    static constexpr size_t kBasebandFirTaps = 7;
    static constexpr size_t kMaxPendingReports = 64;

    struct HdlcStream {
        int lastRawBit{0};
        int shiftReg{0};
        bool inFrame{false};
        int onesCount{0};
        std::vector<int> bitBuffer;

        void reset() {
            lastRawBit = 0;
            shiftReg = 0;
            inFrame = false;
            onesCount = 0;
            bitBuffer.clear();
        }
    };

    void initBasebandFilter() {
        // Short Gaussian smoothing kernel (~1 bit width, sigma = 0.22 * samplesPerBit):
        // strongly suppresses high-frequency FM discriminator noise without closing the BT=0.4 GMSK eye.
        const double sigma = std::max(0.7, samplesPerBit_ * 0.22);
        const int center = static_cast<int>(kBasebandFirTaps / 2);
        double sum = 0.0;
        for (size_t n = 0; n < kBasebandFirTaps; ++n) {
            const double d = static_cast<double>(static_cast<int>(n) - center);
            const double coeff = std::exp(-0.5 * (d / sigma) * (d / sigma));
            firTaps_[n] = static_cast<float>(coeff);
            sum += coeff;
        }
        if (sum > 1e-12) {
            for (float& tap : firTaps_) {
                tap = static_cast<float>(tap / sum);
            }
        }
        firBuffer_.fill(0.0f);
    }

    void processBitForStream(int rawBit, HdlcStream& s) {
        // ITU-R M.1371 NRZI decoding: no transition = 1, transition = 0.
        // Note: NRZI is inherently invariant to FM discriminator polarity inversion.
        const int nrziBit = (rawBit == s.lastRawBit) ? 1 : 0;
        s.lastRawBit = rawBit;

        handleNrziBit(nrziBit, s);
    }

    void handleNrziBit(int bit, HdlcStream& s) {
        s.shiftReg = ((s.shiftReg << 1) | bit) & 0xFF;

        // HDLC Start/End Flag: 01111110 (0x7E)
        if (s.shiftReg == 0x7E) {
            if (s.inFrame && s.bitBuffer.size() >= 7) {
                const size_t frameBits = s.bitBuffer.size() - 7;
                if (frameBits >= 88 && frameBits <= 1040 && (frameBits % 8) == 0) {
                    std::vector<int> wireBits(s.bitBuffer.begin(), s.bitBuffer.begin() + static_cast<std::ptrdiff_t>(frameBits));
                    processFrame(wireBits);
                }
            }
            s.bitBuffer.clear();
            s.inFrame = true;
            s.onesCount = 0;
            return;
        }

        if (!s.inFrame) return;

        if (bit == 1) {
            s.onesCount++;
            if (s.onesCount >= 7) {
                // HDLC Abort (7+ consecutive '1's)
                s.inFrame = false;
                s.bitBuffer.clear();
                s.onesCount = 0;
                return;
            }
            s.bitBuffer.push_back(1);
        } else {
            if (s.onesCount == 5) {
                // Bit-destuffing: discard stuffed '0' immediately following five '1's
                s.onesCount = 0;
                return;
            }
            s.onesCount = 0;
            s.bitBuffer.push_back(0);
        }

        if (s.bitBuffer.size() > 1056) {
            s.inFrame = false;
            s.bitBuffer.clear();
            s.onesCount = 0;
        }
    }

    bool processFrame(const std::vector<int>& wireBits) {
        // STRICT ITU-R M.1371 CRC-16 FILTER: reject every frame that fails FCS check
        if (!checkCrc16(wireBits)) {
            return false;
        }

        // Deduplicate identical frames decoded by adjacent parallel slicer phases within ~6 ms
        if (!lastDecodedWireBits_.empty() &&
            sampleCount_ >= lastDecodedSample_ &&
            (sampleCount_ - lastDecodedSample_) < static_cast<uint64_t>(sampleRate_ / 150) &&
            wireBits == lastDecodedWireBits_) {
            return true;
        }
        lastDecodedSample_ = sampleCount_;
        lastDecodedWireBits_ = wireBits;

        // Reverse each 8-bit byte from HDLC wire order (LSB-first) to AIS payload order (MSB-first)
        const std::vector<int> payloadBits = wireBitsToPayloadBits(wireBits);

        std::string activeChannel;
        {
            std::lock_guard<std::mutex> lock(mutex_);
            activeChannel = channelLabel_;
        }

        const int rawMsgType = (payloadBits.size() >= 6) ? getUInt(payloadBits, 0, 6) : -1;
        const uint32_t rawMmsi = (payloadBits.size() >= 38) ? static_cast<uint32_t>(getUInt(payloadBits, 8, 30)) : 0;
        std::clog << "[AIS CRC-OK RAW]";
        if (!activeChannel.empty()) std::clog << " ch=" << activeChannel << " |";
        std::clog << " msg_type=" << rawMsgType
                  << " | bits=" << payloadBits.size()
                  << " | mmsi=" << rawMmsi << std::endl;

        AisPositionReport report;
        if (!decodePacket(payloadBits, report)) {
            std::clog << "[AIS PARSE SKIPPED]";
            if (!activeChannel.empty()) std::clog << " ch=" << activeChannel << " |";
            std::clog << " msg_type=" << rawMsgType
                      << " | bits=" << payloadBits.size()
                      << " | mmsi=" << rawMmsi << std::endl;
            return false;
        }

        std::ostringstream ss;
        if (report.msgType >= 1 && report.msgType <= 3) {
            ss << "[AIS DECODED] MMSI: " << report.mmsi;
            if (report.hasPosition) {
                ss << " | Pos: " << std::fixed << std::setprecision(4)
                   << std::abs(report.latitude) << (report.latitude >= 0 ? "°N" : "°S") << ", "
                   << std::abs(report.longitude) << (report.longitude >= 0 ? "°E" : "°W");
            }
            ss << " | Speed: " << std::fixed << std::setprecision(1) << report.speedKnots << " kts"
               << " | Course: " << std::fixed << std::setprecision(1) << report.courseDegrees << "°";
            if (report.navStatus >= 0 && report.navStatus <= 15) {
                ss << " | NavStatus: " << report.navStatus;
            }
            ss << " | Type " << report.msgType;
        } else if (report.msgType == 4 || report.msgType == 11) {
            ss << "[AIS BASE] MMSI: " << report.mmsi;
            if (report.hasPosition) {
                ss << " | Pos: " << std::fixed << std::setprecision(4)
                   << std::abs(report.latitude) << (report.latitude >= 0 ? "°N" : "°S") << ", "
                   << std::abs(report.longitude) << (report.longitude >= 0 ? "°E" : "°W");
            }
            ss << " | Type " << report.msgType;
        } else if (report.msgType == 5) {
            ss << "[AIS TYPE 5 STATIC] MMSI: " << report.mmsi
               << " | Ver: " << report.aisVersion
               << " | IMO: " << report.imoNumber
               << " | Name: " << (report.vesselName.empty() ? "-" : report.vesselName)
               << " | Call: " << (report.callSign.empty() ? "-" : report.callSign)
               << " | Type: " << report.shipType
               << " | Dim: " << report.dimensionBow << "x" << report.dimensionStern << "x" << report.dimensionPort << "x" << report.dimensionStarboard << "m"
               << " | EPFD: " << report.epfdFixType
               << " | ETA: " << std::setfill('0') << std::setw(2) << report.etaMonth << "-"
               << std::setw(2) << report.etaDay << " " << std::setw(2) << report.etaHour << ":"
               << std::setw(2) << report.etaMinute << std::setfill(' ')
               << " | Draught: " << std::fixed << std::setprecision(1) << (report.draught / 10.0) << "m"
               << " | Dest: " << (report.destination.empty() ? "-" : report.destination)
               << " | DTE: " << report.dte
               << " | Msg Type 5";
        } else if (report.msgType == 18 || report.msgType == 19) {
            ss << "[AIS CLASS B] MMSI: " << report.mmsi;
            if (!report.vesselName.empty()) ss << " | Name: " << report.vesselName;
            if (report.hasPosition) {
                ss << " | Pos: " << std::fixed << std::setprecision(4)
                   << std::abs(report.latitude) << (report.latitude >= 0 ? "°N" : "°S") << ", "
                   << std::abs(report.longitude) << (report.longitude >= 0 ? "°E" : "°W");
            }
            ss << " | Speed: " << std::fixed << std::setprecision(1) << report.speedKnots << " kts"
               << " | Course: " << std::fixed << std::setprecision(1) << report.courseDegrees << "°";
            if (report.shipType > 0) ss << " | Type: " << report.shipType;
            ss << " | Type " << report.msgType;
        } else if (report.msgType == 21) {
            ss << "[AIS ATON] MMSI: " << report.mmsi;
            if (!report.vesselName.empty()) ss << " | Name: " << report.vesselName;
            if (report.hasPosition) {
                ss << " | Pos: " << std::fixed << std::setprecision(4)
                   << std::abs(report.latitude) << (report.latitude >= 0 ? "°N" : "°S") << ", "
                   << std::abs(report.longitude) << (report.longitude >= 0 ? "°E" : "°W");
            }
            ss << " | Type 21";
        } else if (report.msgType == 24) {
            ss << "[AIS TYPE 24 STATIC] MMSI: " << report.mmsi;
            if (!report.vesselName.empty()) ss << " | Name: " << report.vesselName;
            if (!report.callSign.empty()) ss << " | Call: " << report.callSign;
            if (report.shipType > 0) ss << " | Type: " << report.shipType;
            ss << " | Msg Type 24";
        } else {
            ss << "[AIS MSG] Type " << report.msgType << " | MMSI: " << report.mmsi;
        }

        if (!activeChannel.empty()) {
            ss << " | Ch: " << activeChannel;
        }

        const std::string formatted = ss.str();
        std::clog << formatted << std::endl;

        std::lock_guard<std::mutex> lock(mutex_);
        decodedPacketCount_++;
        if (pendingReports_.size() >= kMaxPendingReports) {
            pendingReports_.pop_front();
        }
        pendingReports_.push_back(formatted);
        lastFormattedReport_ = formatted;
        return true;
    }

    static bool isValidPosition(double lat, double lon) {
        return std::abs(lat) <= 90.0 && std::abs(lon) <= 180.0;
    }

    // Decode AIS payload (already MSB-first logical bit order, 16-bit FCS stripped)
    bool decodePacket(const std::vector<int>& bits, AisPositionReport& report) const {
        if (bits.size() < 72) return false;

        const int msgId = getUInt(bits, 0, 6);
        if (msgId < 1 || msgId > 27) return false;

        report.msgType = msgId;
        report.repeatIndicator = getUInt(bits, 6, 2);
        report.mmsi = static_cast<uint32_t>(getUInt(bits, 8, 30));
        if (report.mmsi == 0) return false;

        if (report.msgType >= 1 && report.msgType <= 3) {
            if (bits.size() < 168) return false;
            report.navStatus = getUInt(bits, 38, 4);
            const int rawSog = getUInt(bits, 50, 10);
            report.speedKnots = (rawSog == 1023) ? 0.0 : (rawSog / 10.0);
            const double lon = getInt(bits, 61, 28) / 600000.0;
            const double lat = getInt(bits, 89, 27) / 600000.0;
            if (isValidPosition(lat, lon)) {
                report.hasPosition = true;
                report.latitude = lat;
                report.longitude = lon;
            }
            const int rawCog = getUInt(bits, 116, 12);
            report.courseDegrees = (rawCog >= 3600) ? 0.0 : (rawCog / 10.0);
            return true;
        }

        if (report.msgType == 4 || report.msgType == 11) {
            if (bits.size() < 168) return false;
            const double lon = getInt(bits, 79, 28) / 600000.0;
            const double lat = getInt(bits, 107, 27) / 600000.0;
            if (isValidPosition(lat, lon)) {
                report.hasPosition = true;
                report.latitude = lat;
                report.longitude = lon;
            }
            return true;
        }

        if (report.msgType == 5) {
            if (bits.size() < 424) return false;
            report.aisVersion = getUInt(bits, 38, 2);
            report.imoNumber = static_cast<uint32_t>(getUInt(bits, 40, 30));
            report.callSign = decodeSixBitAscii(bits, 70, 7);
            report.vesselName = decodeSixBitAscii(bits, 112, 20);
            report.shipType = getUInt(bits, 232, 8);
            report.dimensionBow = getUInt(bits, 240, 9);
            report.dimensionStern = getUInt(bits, 249, 9);
            report.dimensionPort = getUInt(bits, 258, 6);
            report.dimensionStarboard = getUInt(bits, 264, 6);
            report.epfdFixType = getUInt(bits, 270, 4);
            report.etaMonth = getUInt(bits, 274, 4);
            report.etaDay = getUInt(bits, 278, 5);
            report.etaHour = getUInt(bits, 283, 5);
            report.etaMinute = getUInt(bits, 288, 6);
            report.draught = getUInt(bits, 294, 8);
            report.destination = decodeSixBitAscii(bits, 302, 20);
            report.dte = getUInt(bits, 422, 1);
            report.spare = getUInt(bits, 423, 1);
            return true;
        }

        if (report.msgType == 18 || report.msgType == 19) {
            if (bits.size() < 168) return false;
            const int rawSog = getUInt(bits, 46, 10);
            report.speedKnots = (rawSog == 1023) ? 0.0 : (rawSog / 10.0);
            const double lon = getInt(bits, 57, 28) / 600000.0;
            const double lat = getInt(bits, 85, 27) / 600000.0;
            if (isValidPosition(lat, lon)) {
                report.hasPosition = true;
                report.latitude = lat;
                report.longitude = lon;
            }
            const int rawCog = getUInt(bits, 112, 12);
            report.courseDegrees = (rawCog >= 3600) ? 0.0 : (rawCog / 10.0);
            if (report.msgType == 19 && bits.size() >= 312) {
                report.vesselName = decodeSixBitAscii(bits, 143, 20);
                report.shipType = getUInt(bits, 263, 8);
            }
            return true;
        }

        if (report.msgType == 21) {
            if (bits.size() < 272) return false;
            report.vesselName = decodeSixBitAscii(bits, 43, 20);
            const double lon = getInt(bits, 164, 28) / 600000.0;
            const double lat = getInt(bits, 192, 27) / 600000.0;
            if (isValidPosition(lat, lon)) {
                report.hasPosition = true;
                report.latitude = lat;
                report.longitude = lon;
            }
            return true;
        }

        if (report.msgType == 24) {
            if (bits.size() < 160) return false;
            const int part = getUInt(bits, 38, 2);
            if (part == 0) {
                report.vesselName = decodeSixBitAscii(bits, 40, 20);
                return true;
            } else if (part == 1 && bits.size() >= 168) {
                report.shipType = getUInt(bits, 40, 8);
                report.callSign = decodeSixBitAscii(bits, 90, 7);
                return true;
            }
            return false;
        }

        // Accept other valid CRC-16 AIS messages (e.g. Type 6, 7, 8, 9, 12, 14, 15, 27)
        return true;
    }

    static std::string decodeSixBitAscii(const std::vector<int>& bits, size_t startBit, size_t charCount) {
        std::string result;
        for (size_t i = 0; i < charCount; ++i) {
            const size_t bitIdx = startBit + i * 6;
            if (bitIdx + 6 > bits.size()) break;
            const int code = getUInt(bits, bitIdx, 6);
            if (code == 0) break; // '@' padding marks end of text in AIS
            const char ch = (code < 32) ? static_cast<char>(code + 64) : static_cast<char>(code);
            if (ch == '@') break;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') ||
                ch == ' ' || ch == '-' || ch == '.' || ch == '/' || ch == ',') {
                result += ch;
            }
        }
        while (!result.empty() && (result.back() == ' ' || result.back() == '@')) {
            result.pop_back();
        }
        return result;
    }

    static int getUInt(const std::vector<int>& bits, size_t start, size_t len) {
        if (start + len > bits.size()) return 0;
        int val = 0;
        for (size_t i = 0; i < len; ++i) {
            val = (val << 1) | (bits[start + i] & 1);
        }
        return val;
    }

    static int getInt(const std::vector<int>& bits, size_t start, size_t len) {
        int val = getUInt(bits, start, len);
        if (start < bits.size() && (bits[start] & 1) == 1) {
            val -= (1 << len);
        }
        return val;
    }

    int sampleRate_{48000};
    double samplesPerBit_{5.0};
    int phaseCount_{5};
    int dcWindowSize_{50};

    std::array<float, kBasebandFirTaps> firTaps_{};
    std::array<float, kBasebandFirTaps> firBuffer_{};
    size_t firPos_{0};

    std::vector<float> dcWindow_;
    size_t dcWindowPos_{0};
    size_t dcWindowFill_{0};

    float lastAcSample_{0.0f};
    double pllPhase_{2.5};
    uint64_t sampleCount_{0};

    std::vector<HdlcStream> phaseStreams_;
    HdlcStream pllStream_;

    uint64_t lastDecodedSample_{0};
    std::vector<int> lastDecodedWireBits_;

    mutable std::mutex mutex_;
    std::string channelLabel_;
    uint64_t decodedPacketCount_{0};
    mutable std::deque<std::string> pendingReports_;
    mutable std::string lastFormattedReport_;
};

#endif // RADIO_AIS_DECODER_H
