#include "AisDecoder.h"
#include "NfmIqDecimator.h"

#include <cmath>
#include <cstdint>
#include <iostream>
#include <random>
#include <string>
#include <vector>

namespace {

constexpr double kPi = 3.14159265358979323846;

std::vector<int> hexToBits(const std::string& hex) {
    std::vector<int> bits;
    bits.reserve(hex.size() * 4);
    for (char ch : hex) {
        int v = 0;
        if (ch >= '0' && ch <= '9') v = ch - '0';
        else if (ch >= 'A' && ch <= 'F') v = 10 + (ch - 'A');
        else if (ch >= 'a' && ch <= 'f') v = 10 + (ch - 'a');
        bits.push_back((v >> 3) & 1);
        bits.push_back((v >> 2) & 1);
        bits.push_back((v >> 1) & 1);
        bits.push_back(v & 1);
    }
    return bits;
}

void setUInt(std::vector<int>& bits, size_t start, size_t len, uint64_t val) {
    for (size_t i = 0; i < len; ++i) {
        bits[start + i] = static_cast<int>((val >> (len - 1 - i)) & 1ULL);
    }
}

void setInt(std::vector<int>& bits, size_t start, size_t len, int64_t val) {
    const uint64_t mask = (len >= 64) ? ~0ULL : ((1ULL << len) - 1ULL);
    setUInt(bits, start, len, static_cast<uint64_t>(val) & mask);
}

void setSixBitAscii(std::vector<int>& bits, size_t start, size_t charCount, const std::string& text) {
    for (size_t i = 0; i < charCount; ++i) {
        char ch = (i < text.size()) ? text[i] : '@';
        int code = 0;
        if (ch >= '@' && ch <= '_') code = ch - 64;
        else if (ch >= ' ' && ch <= '?') code = ch;
        else code = 0;
        setUInt(bits, start + i * 6, 6, static_cast<uint64_t>(code));
    }
}

// Convert MSB-first AIS payload bits to ITU-R M.1371 HDLC wire bits (LSB-first per byte + 16-bit FCS)
std::vector<int> encodeHdlcWireBits(const std::vector<int>& payloadBits) {
    const size_t byteCount = payloadBits.size() / 8;
    std::vector<uint8_t> bytes(byteCount, 0);
    for (size_t b = 0; b < byteCount; ++b) {
        uint8_t v = 0;
        for (size_t i = 0; i < 8; ++i) {
            v = static_cast<uint8_t>((v << 1) | (payloadBits[b * 8 + i] & 1));
        }
        bytes[b] = v;
    }

    // ITU-R M.1371 / ISO 13239 CRC-16-CCITT (reflected poly 0x8408, init 0xFFFF, XOR-out 0xFFFF)
    uint16_t crc = 0xFFFF;
    for (uint8_t byte : bytes) {
        crc ^= byte;
        for (int i = 0; i < 8; ++i) {
            if (crc & 1) crc = static_cast<uint16_t>((crc >> 1) ^ 0x8408);
            else crc >>= 1;
        }
    }
    const uint16_t fcs = static_cast<uint16_t>(crc ^ 0xFFFF);

    std::vector<int> wireBits;
    wireBits.reserve((byteCount + 2) * 8);
    // Payload bytes transmitted LSB-first
    for (uint8_t byte : bytes) {
        for (int i = 0; i < 8; ++i) {
            wireBits.push_back((byte >> i) & 1);
        }
    }
    // FCS transmitted LSB-first (low byte then high byte)
    for (int i = 0; i < 16; ++i) {
        wireBits.push_back((fcs >> i) & 1);
    }
    return wireBits;
}

// Build full NRZI symbol stream (+1/-1): ramp/preamble + 0x7E + bit-stuffed wireBits + 0x7E + ramp-down
std::vector<int> buildNrziBurst(const std::vector<int>& wireBits) {
    std::vector<int> hdlcBits;
    // 24-bit training sequence: 01010101...
    for (int i = 0; i < 24; ++i) {
        hdlcBits.push_back(i & 1);
    }
    // Start flag 0x7E = 01111110
    const int flag[8] = {0, 1, 1, 1, 1, 1, 1, 0};
    for (int b : flag) hdlcBits.push_back(b);

    // Bit stuffing
    int ones = 0;
    for (int bit : wireBits) {
        hdlcBits.push_back(bit);
        if (bit == 1) {
            ones++;
            if (ones == 5) {
                hdlcBits.push_back(0);
                ones = 0;
            }
        } else {
            ones = 0;
        }
    }

    // End flag 0x7E
    for (int b : flag) hdlcBits.push_back(b);
    // Trailing guard bits
    for (int i = 0; i < 16; ++i) hdlcBits.push_back(i & 1);

    // NRZI encode: 0 -> flip polarity, 1 -> keep polarity
    std::vector<int> symbols;
    symbols.reserve(hdlcBits.size());
    int state = 1;
    for (int bit : hdlcBits) {
        if (bit == 0) state = -state;
        symbols.push_back(state);
    }
    return symbols;
}

// Synthesize a realistic 2.4 MSPS GMSK (BT=0.4, h=0.5) RF burst with carrier offset,
// strong out-of-band interferers (AIS 2 at +50 kHz + paging carrier at +250 kHz),
// wideband AWGN noise, and 8-bit RTL-SDR quantization, then feed into NfmIqDecimator -> AisDecoder.
void feedGmskRfBurst(
    radio::NfmIqDecimator& decimator,
    AisDecoder& decoder,
    const std::vector<int>& wireBits,
    double cfoHz,
    double noiseStd,
    double interferer50kAmp,
    double interferer250kAmp,
    int fractionalSampleOffset,
    std::mt19937& rng)
{
    constexpr double kFs = 2'400'000.0;
    constexpr int kSamplesPerBit = 250; // 2,400,000 / 9,600
    constexpr double kDeviationHz = 2400.0; // h = 0.5 at 9600 bps

    const std::vector<int> nrziSymbols = buildNrziBurst(wireBits);

    // Gaussian pulse shaping filter at 48 kSPS (5 samples/bit, BT = 0.4)
    constexpr int kSpb48 = 5;
    constexpr int kGaussLen = 15; // 3 bit periods
    constexpr double kBt = 0.4;
    const double sigma = std::sqrt(std::log(2.0)) / (2.0 * kPi * kBt) * kSpb48;
    std::vector<double> gauss(kGaussLen, 0.0);
    double gSum = 0.0;
    for (int i = 0; i < kGaussLen; ++i) {
        const double t = static_cast<double>(i - kGaussLen / 2);
        gauss[static_cast<size_t>(i)] = std::exp(-0.5 * (t / sigma) * (t / sigma));
        gSum += gauss[static_cast<size_t>(i)];
    }
    for (double& g : gauss) g /= gSum;

    // Upsample NRZI to 48 kSPS and apply Gaussian shaping
    std::vector<double> raw48(nrziSymbols.size() * kSpb48 + 40, 0.0);
    for (size_t s = 0; s < nrziSymbols.size(); ++s) {
        for (int k = 0; k < kSpb48; ++k) {
            raw48[20 + s * kSpb48 + static_cast<size_t>(k)] = static_cast<double>(nrziSymbols[s]);
        }
    }
    std::vector<double> shaped48(raw48.size(), 0.0);
    for (size_t n = 0; n < raw48.size(); ++n) {
        double acc = 0.0;
        for (int k = 0; k < kGaussLen; ++k) {
            const int src = static_cast<int>(n) - k + kGaussLen / 2;
            if (src >= 0 && src < static_cast<int>(raw48.size())) {
                acc += raw48[static_cast<size_t>(src)] * gauss[static_cast<size_t>(k)];
            }
        }
        shaped48[n] = acc;
    }

    // Lead-in noise (10 ms = 24,000 samples + fractional offset)
    std::normal_distribution<double> awgn(0.0, noiseStd);
    double dcI = 0.0f, dcQ = 0.0f;
    const double iqDcAlpha = 0.00002;
    double phaseSig = 0.37;
    double phase50k = 1.1;
    double phase250k = 2.3;
    const double step50k = 2.0 * kPi * 50'000.0 / kFs;
    const double step250k = 2.0 * kPi * 250'000.0 / kFs;

    auto pushIqSample = [&](double sigI, double sigQ) {
        // Add strong out-of-band interferers, wideband noise, and slight hardware DC offset
        const double iTotal = sigI
            + interferer50kAmp * std::cos(phase50k)
            + interferer250kAmp * std::cos(phase250k)
            + awgn(rng)
            + 0.015;
        const double qTotal = sigQ
            + interferer50kAmp * std::sin(phase50k)
            + interferer250kAmp * std::sin(phase250k)
            + awgn(rng)
            - 0.012;
        phase50k += step50k;
        phase250k += step250k;

        // Quantize like RTL-SDR 8-bit unsigned IQ
        const uint8_t bI = static_cast<uint8_t>(std::clamp(std::lround(iTotal * 127.5 + 127.5), 0L, 255L));
        const uint8_t bQ = static_cast<uint8_t>(std::clamp(std::lround(qTotal * 127.5 + 127.5), 0L, 255L));

        const float rawI = (static_cast<float>(bI) - 127.5f) / 127.5f;
        const float rawQ = (static_cast<float>(bQ) - 127.5f) / 127.5f;
        dcI += iqDcAlpha * (rawI - dcI);
        dcQ += iqDcAlpha * (rawQ - dcQ);

        float audioHz = 0.0f;
        float aisHz = 0.0f;
        if (decimator.processSample(static_cast<float>(rawI - dcI), static_cast<float>(rawQ - dcQ), audioHz, aisHz)) {
            decoder.processSample(aisHz);
        }
    };

    const int leadNoise = 24'000 + fractionalSampleOffset;
    for (int i = 0; i < leadNoise; ++i) {
        pushIqSample(0.0, 0.0);
    }

    // Transmit GMSK burst at 2.4 MSPS (50 input samples per 48 kSPS shaped sample)
    const double sigAmp = 0.12;
    for (size_t n = 0; n < shaped48.size(); ++n) {
        const double fNext = (n + 1 < shaped48.size()) ? shaped48[n + 1] : shaped48[n];
        for (int sub = 0; sub < 50; ++sub) {
            const double frac = static_cast<double>(sub) / 50.0;
            const double instSym = shaped48[n] * (1.0 - frac) + fNext * frac;
            const double instFreqHz = cfoHz + instSym * kDeviationHz;
            phaseSig += 2.0 * kPi * instFreqHz / kFs;
            pushIqSample(sigAmp * std::cos(phaseSig), sigAmp * std::sin(phaseSig));
        }
    }

    // Trail noise (10 ms)
    for (int i = 0; i < 24'000; ++i) {
        pushIqSample(0.0, 0.0);
    }
}

bool require(bool cond, const std::string& msg) {
    if (!cond) {
        std::cerr << "FAIL: " << msg << std::endl;
        return false;
    }
    return true;
}

} // namespace

int main() {
    // 1. Direct CRC-16 + per-byte bit reversal verification on known Type 1 vector
    // MMSI 244670316, Lat 51.89475 N, Lon 4.379285 E, SOG 0.0 kts, COG 70.6 deg
    const std::vector<int> type1Payload = hexToBits("043A557DB3E00008140BF99DB1C522C2FF9C08824F");
    const std::vector<int> type1Wire = encodeHdlcWireBits(type1Payload);

    if (!require(type1Wire.size() == 184, "Type 1 wire bits should be 184")) return 1;
    if (!require(AisDecoder::checkCrc16(type1Wire), "Valid Type 1 wire bits must pass strict CRC-16")) return 1;

    // Flip EVERY single bit position and assert strict CRC-16 rejects ALL 184 single-bit errors
    for (size_t i = 0; i < type1Wire.size(); ++i) {
        std::vector<int> corrupted = type1Wire;
        corrupted[i] ^= 1;
        if (!require(!AisDecoder::checkCrc16(corrupted), "Single-bit error at bit " + std::to_string(i) + " must fail strict CRC-16")) {
            return 1;
        }
    }

    // 1b. Direct processDestuffedFrameForTest check
    {
        AisDecoder directDec(48000);
        if (!require(directDec.processDestuffedFrameForTest(type1Wire), "Direct processDestuffedFrameForTest must succeed")) return 1;
        std::cout << "Direct decode -> " << directDec.formattedReport() << std::endl;
    }

    // 1c. Clean 48 kSPS noiseless baseband test (bypassing RF decimator)
    {
        AisDecoder cleanDec(48000);
        const auto syms = buildNrziBurst(type1Wire);
        for (int i = 0; i < 100; ++i) cleanDec.processSample(0.0f);
        for (int s : syms) {
            for (int k = 0; k < 5; ++k) cleanDec.processSample(static_cast<float>(s * 2400.0));
        }
        for (int i = 0; i < 100; ++i) cleanDec.processSample(0.0f);
        std::cout << "Clean 48k decode (count=" << cleanDec.decodedPacketCount() << ") -> " << cleanDec.formattedReport() << std::endl;
    }

    // 2. End-to-end 2.4 MSPS GMSK RF tests across carrier offsets, fractional phases, noise, and strong interferers
    std::mt19937 rng(42);
    const double testOffsetsHz[] = {0.0, 3500.0, -4800.0};
    for (int idx = 0; idx < 3; ++idx) {
        radio::NfmIqDecimator decimator;
        AisDecoder decoder(48000);
        feedGmskRfBurst(
            decimator, decoder, type1Wire,
            /*cfoHz=*/testOffsetsHz[idx],
            /*noiseStd=*/0.08,
            /*interferer50kAmp=*/0.30,  // AIS 2 interferer (+8 dB stronger than AIS 1!)
            /*interferer250kAmp=*/0.40, // Strong VHF interferer (+10 dB stronger!)
            /*fractionalSampleOffset=*/idx * 17,
            rng);
        const std::string report = decoder.formattedReport();
        std::cout << "Offset " << testOffsetsHz[idx] << " Hz -> " << report << std::endl;
        if (!require(decoder.decodedPacketCount() == 1, "Expected exactly 1 decoded packet at CFO " + std::to_string(testOffsetsHz[idx]))) return 1;
        if (!require(report.find("MMSI: 244670316") != std::string::npos, "Missing MMSI 244670316")) return 1;
        if (!require(report.find("51.8948°N, 4.3793°E") != std::string::npos, "Wrong position in report: " + report)) return 1;
        if (!require(report.find("Course: 70.6°") != std::string::npos, "Wrong course in report: " + report)) return 1;
        if (!require(report.find("NavStatus: 15") != std::string::npos, "Missing NavStatus in Type 1 report: " + report)) return 1;
    }

    // 3. End-to-end Type 5 Static & Voyage Data (424 payload bits -> 440 wire bits) with +2200 Hz CFO
    {
        std::vector<int> type5Payload(424, 0);
        setUInt(type5Payload, 0, 6, 5);
        setUInt(type5Payload, 8, 30, 219012345);
        setUInt(type5Payload, 38, 2, 0);
        setUInt(type5Payload, 40, 30, 9321483);
        setSixBitAscii(type5Payload, 70, 7, "OUJD2");
        setSixBitAscii(type5Payload, 112, 20, "MAERSK COPENHAGEN");
        setUInt(type5Payload, 232, 8, 70);
        setUInt(type5Payload, 240, 9, 200);
        setUInt(type5Payload, 249, 9, 100);
        setUInt(type5Payload, 258, 6, 20);
        setUInt(type5Payload, 264, 6, 20);
        setUInt(type5Payload, 270, 4, 1);
        setUInt(type5Payload, 274, 4, 12);
        setUInt(type5Payload, 278, 5, 31);
        setUInt(type5Payload, 283, 5, 18);
        setUInt(type5Payload, 288, 6, 30);
        setUInt(type5Payload, 294, 8, 115);
        setSixBitAscii(type5Payload, 302, 20, "COPENHAGEN");

        const std::vector<int> type5Wire = encodeHdlcWireBits(type5Payload);
        radio::NfmIqDecimator decimator;
        AisDecoder decoder(48000);
        feedGmskRfBurst(decimator, decoder, type5Wire, 2200.0, 0.06, 0.25, 0.30, 29, rng);
        const std::string report = decoder.formattedReport();
        std::cout << "Type 5 -> " << report << std::endl;
        if (!require(decoder.decodedPacketCount() == 1, "Type 5 must decode")) return 1;
        if (!require(report.find("MMSI: 219012345") != std::string::npos, "Type 5 MMSI mismatch")) return 1;
        if (!require(report.find("Name: MAERSK COPENHAGEN") != std::string::npos, "Type 5 Name mismatch")) return 1;
        if (!require(report.find("Call: OUJD2") != std::string::npos, "Type 5 Callsign mismatch")) return 1;
        if (!require(report.find("Dest: COPENHAGEN") != std::string::npos, "Type 5 Dest mismatch")) return 1;
    }

    // 4. End-to-end Type 4 Base Station Report & Type 24 Part A (160-bit) + Part B (168-bit)
    {
        std::vector<int> type4Payload(168, 0);
        setUInt(type4Payload, 0, 6, 4);
        setUInt(type4Payload, 8, 30, 2190047);
        setInt(type4Payload, 79, 28, static_cast<int64_t>(std::llround(12.5683 * 600000.0)));
        setInt(type4Payload, 107, 27, static_cast<int64_t>(std::llround(55.6761 * 600000.0)));

        std::vector<int> type24APayload(160, 0);
        setUInt(type24APayload, 0, 6, 24);
        setUInt(type24APayload, 8, 30, 219099999);
        setUInt(type24APayload, 38, 2, 0);
        setSixBitAscii(type24APayload, 40, 20, "NORDIC PILOT");

        std::vector<int> type24BPayload(168, 0);
        setUInt(type24BPayload, 0, 6, 24);
        setUInt(type24BPayload, 8, 30, 219099999);
        setUInt(type24BPayload, 38, 2, 1);
        setUInt(type24BPayload, 40, 8, 50);
        setSixBitAscii(type24BPayload, 90, 7, "XP4321");

        radio::NfmIqDecimator decimator;
        AisDecoder decoder(48000);
        feedGmskRfBurst(decimator, decoder, encodeHdlcWireBits(type4Payload), -1800.0, 0.06, 0.25, 0.25, 11, rng);
        feedGmskRfBurst(decimator, decoder, encodeHdlcWireBits(type24APayload), 1400.0, 0.06, 0.25, 0.25, 23, rng);
        feedGmskRfBurst(decimator, decoder, encodeHdlcWireBits(type24BPayload), -900.0, 0.06, 0.25, 0.25, 37, rng);

        if (!require(decoder.decodedPacketCount() == 3, "Expected 3 queued packets (Type 4, 24A, 24B)")) return 1;
        const std::string r1 = decoder.formattedReport();
        const std::string r2 = decoder.formattedReport();
        const std::string r3 = decoder.formattedReport();
        std::cout << "Queued 1 -> " << r1 << "\nQueued 2 -> " << r2 << "\nQueued 3 -> " << r3 << std::endl;
        if (!require(r1.find("MMSI: 2190047") != std::string::npos && r1.find("55.6761°N, 12.5683°E") != std::string::npos, "Type 4 mismatch")) return 1;
        if (!require(r2.find("Name: NORDIC PILOT") != std::string::npos, "Type 24A mismatch")) return 1;
        if (!require(r3.find("Call: XP4321") != std::string::npos && r3.find("Type: 50") != std::string::npos, "Type 24B mismatch")) return 1;
    }

    // 5. Corrupted GMSK burst (1-bit flipped) MUST be rejected by strict CRC-16
    {
        std::vector<int> corruptedWire = type1Wire;
        corruptedWire[42] ^= 1;
        radio::NfmIqDecimator decimator;
        AisDecoder decoder(48000);
        feedGmskRfBurst(decimator, decoder, corruptedWire, 0.0, 0.02, 0.0, 0.0, 0, rng);
        if (!require(decoder.decodedPacketCount() == 0, "Corrupted burst must be rejected by strict CRC-16")) return 1;
    }

    // 6. Pure wideband noise (1 second = 2.4M IQ samples) MUST produce 0 false positives
    {
        radio::NfmIqDecimator decimator;
        AisDecoder decoder(48000);
        std::normal_distribution<float> awgn(0.0f, 0.25f);
        for (int i = 0; i < 2'400'000; ++i) {
            float aHz = 0.0f, aisHz = 0.0f;
            if (decimator.processSample(awgn(rng), awgn(rng), aHz, aisHz)) {
                decoder.processSample(aisHz);
            }
        }
        if (!require(decoder.decodedPacketCount() == 0, "Pure noise must produce 0 decoded packets")) return 1;
    }

    // 7. Simultaneous Dual-Channel Split (±25 kHz around 162.000 MHz):
    //    AIS 1 (-25 kHz + 1800 Hz CFO) AND AIS 2 (+25 kHz - 2100 Hz CFO) overlapping at the exact same time!
    {
        std::vector<int> type18Payload(168, 0);
        setUInt(type18Payload, 0, 6, 18);
        setUInt(type18Payload, 8, 30, 219055555);
        setUInt(type18Payload, 46, 10, 84); // 8.4 kts
        setInt(type18Payload, 57, 28, static_cast<int64_t>(std::llround(12.6123 * 600000.0)));
        setInt(type18Payload, 85, 27, static_cast<int64_t>(std::llround(55.7012 * 600000.0)));
        setUInt(type18Payload, 112, 12, 1450); // 145.0 deg
        const std::vector<int> ais2Wire = encodeHdlcWireBits(type18Payload);

        auto shapeBurst = [](const std::vector<int>& wireBits) {
            const std::vector<int> nrzi = buildNrziBurst(wireBits);
            constexpr int kSpb48 = 5;
            constexpr int kGaussLen = 15;
            constexpr double kBt = 0.4;
            const double sigma = std::sqrt(std::log(2.0)) / (2.0 * kPi * kBt) * kSpb48;
            std::vector<double> gauss(kGaussLen, 0.0);
            double gSum = 0.0;
            for (int i = 0; i < kGaussLen; ++i) {
                const double t = static_cast<double>(i - kGaussLen / 2);
                gauss[static_cast<size_t>(i)] = std::exp(-0.5 * (t / sigma) * (t / sigma));
                gSum += gauss[static_cast<size_t>(i)];
            }
            for (double& g : gauss) g /= gSum;

            std::vector<double> raw48(nrzi.size() * kSpb48 + 40, 0.0);
            for (size_t s = 0; s < nrzi.size(); ++s) {
                for (int k = 0; k < kSpb48; ++k) {
                    raw48[20 + s * kSpb48 + static_cast<size_t>(k)] = static_cast<double>(nrzi[s]);
                }
            }
            std::vector<double> shaped(raw48.size(), 0.0);
            for (size_t n = 0; n < raw48.size(); ++n) {
                double acc = 0.0;
                for (int k = 0; k < kGaussLen; ++k) {
                    const int src = static_cast<int>(n) - k + kGaussLen / 2;
                    if (src >= 0 && src < static_cast<int>(raw48.size())) {
                        acc += raw48[static_cast<size_t>(src)] * gauss[static_cast<size_t>(k)];
                    }
                }
                shaped[n] = acc;
            }
            return shaped;
        };

        const std::vector<double> shapedAis1 = shapeBurst(type1Wire);
        const std::vector<double> shapedAis2 = shapeBurst(ais2Wire);
        const size_t burstLen48 = std::max(shapedAis1.size(), shapedAis2.size());

        radio::NfmIqDecimator decimator;
        AisDecoder decoderAis1(48000);
        AisDecoder decoderAis2(48000);
        decoderAis1.setChannelLabel("AIS 1 (161.975 MHz)");
        decoderAis2.setChannelLabel("AIS 2 (162.025 MHz)");

        constexpr double kFs = 2'400'000.0;
        constexpr double kDev = 2400.0;
        std::normal_distribution<double> awgn(0.0, 0.06);
        double phase1 = 0.15;
        double phase2 = 1.92;
        double dcI = 0.0, dcQ = 0.0;

        auto feedDual = [&](double iSig, double qSig) {
            // Include a strong hardware DC offset at 0 Hz (162.000 MHz) + wideband noise + 8-bit quantization
            const double iTotal = iSig + awgn(rng) + 0.08;
            const double qTotal = qSig + awgn(rng) - 0.07;
            const uint8_t bI = static_cast<uint8_t>(std::clamp(std::lround(iTotal * 127.5 + 127.5), 0L, 255L));
            const uint8_t bQ = static_cast<uint8_t>(std::clamp(std::lround(qTotal * 127.5 + 127.5), 0L, 255L));
            const float rawI = (static_cast<float>(bI) - 127.5f) / 127.5f;
            const float rawQ = (static_cast<float>(bQ) - 127.5f) / 127.5f;
            dcI += 0.00002 * (rawI - dcI);
            dcQ += 0.00002 * (rawQ - dcQ);
            float audioHz = 0.0f, lowerHz = 0.0f, upperHz = 0.0f;
            if (decimator.processSampleDualAis(static_cast<float>(rawI - dcI), static_cast<float>(rawQ - dcQ), audioHz, lowerHz, upperHz)) {
                decoderAis1.processSample(lowerHz);
                decoderAis2.processSample(upperHz);
            }
        };

        for (int i = 0; i < 24'000; ++i) feedDual(0.0, 0.0);
        for (size_t n = 0; n < burstLen48; ++n) {
            const double s1a = (n < shapedAis1.size()) ? shapedAis1[n] : 0.0;
            const double s1b = (n + 1 < shapedAis1.size()) ? shapedAis1[n + 1] : s1a;
            const double s2a = (n < shapedAis2.size()) ? shapedAis2[n] : 0.0;
            const double s2b = (n + 1 < shapedAis2.size()) ? shapedAis2[n + 1] : s2a;
            for (int sub = 0; sub < 50; ++sub) {
                const double frac = static_cast<double>(sub) / 50.0;
                const double sym1 = s1a * (1.0 - frac) + s1b * frac;
                const double sym2 = s2a * (1.0 - frac) + s2b * frac;
                // AIS 1 at -25 kHz (+1800 Hz CFO) and AIS 2 at +25 kHz (-2100 Hz CFO)
                phase1 += 2.0 * kPi * (-25'000.0 + 1800.0 + sym1 * kDev) / kFs;
                phase2 += 2.0 * kPi * (+25'000.0 - 2100.0 + sym2 * kDev) / kFs;
                const double iSig = 0.14 * std::cos(phase1) + 0.14 * std::cos(phase2);
                const double qSig = 0.14 * std::sin(phase1) + 0.14 * std::sin(phase2);
                feedDual(iSig, qSig);
            }
        }
        for (int i = 0; i < 24'000; ++i) feedDual(0.0, 0.0);

        const std::string rep1 = decoderAis1.formattedReport();
        const std::string rep2 = decoderAis2.formattedReport();
        std::cout << "Dual AIS 1 -> " << rep1 << "\nDual AIS 2 -> " << rep2 << std::endl;
        if (!require(decoderAis1.decodedPacketCount() == 1, "Dual split AIS 1 (-25 kHz) must decode exactly 1 packet")) return 1;
        if (!require(decoderAis2.decodedPacketCount() == 1, "Dual split AIS 2 (+25 kHz) must decode exactly 1 packet")) return 1;
        if (!require(rep1.find("MMSI: 244670316") != std::string::npos && rep1.find("Ch: AIS 1 (161.975 MHz)") != std::string::npos, "Dual AIS 1 channel/MMSI mismatch")) return 1;
        if (!require(rep2.find("MMSI: 219055555") != std::string::npos && rep2.find("Ch: AIS 2 (162.025 MHz)") != std::string::npos, "Dual AIS 2 channel/MMSI mismatch")) return 1;
    }

    std::cout << "ALL AIS TESTS PASSED!" << std::endl;
    return 0;
}
