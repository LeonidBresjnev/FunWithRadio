#include "RdsDecoder.h"

#include <algorithm>
#include <cmath>
#include <ctime>
#include <iomanip>
#include <sstream>

namespace radio {

namespace {

constexpr double kInputSampleRate = 2'400'000.0;
constexpr double kRdsCarrierHz = 57'000.0;
constexpr unsigned int kDecimation = 10;
constexpr double kDecodedSampleRate = kInputSampleRate / kDecimation;
constexpr double kRdsBitRate = 1'187.5;
constexpr double kPi = 3.14159265358979323846;
const float kCarrierStepCosine = static_cast<float>(std::cos(2.0 * kPi * kRdsCarrierHz / kInputSampleRate));
const float kCarrierStepSine = static_cast<float>(std::sin(2.0 * kPi * kRdsCarrierHz / kInputSampleRate));
constexpr std::uint16_t kOffsetA = 0x0FC;
constexpr std::uint16_t kOffsetB = 0x198;
constexpr std::uint16_t kOffsetC = 0x168;
constexpr std::uint16_t kOffsetCPrime = 0x350;
constexpr std::uint16_t kOffsetD = 0x1B4;

// Keep one byte per RDS character until RT+ offsets have been applied.
std::string utf8Text(const std::string& text) {
    std::string result;
    for (unsigned char c : text) {
        switch (c) {
            case 0xe1: result += "\xc3\x85"; break;
            case 0xe2: result += "\xc3\x86"; break;
            case 0xe7: result += "\xc3\x98"; break;
            case 0xf1: result += "\xc3\xa5"; break;
            case 0xf2: result += "\xc3\xa6"; break;
            case 0xf7: result += "\xc3\xb8"; break;
            default: result += c < 127 ? static_cast<char>(c) : ' ';
        }
    }
    return result;
}

}

void RdsDecoder::process(float multiplexSample) {
    const float mixedI = multiplexSample * carrierCosine_;
    const float mixedQ = -multiplexSample * carrierSine_;
    const float nextCarrierCosine = carrierCosine_ * kCarrierStepCosine - carrierSine_ * kCarrierStepSine;
    carrierSine_ = carrierSine_ * kCarrierStepCosine + carrierCosine_ * kCarrierStepSine;
    carrierCosine_ = nextCarrierCosine;
    if (++oscillatorNormalizeCount_ == 4096) {
        const float magnitude = std::sqrt(carrierCosine_ * carrierCosine_ + carrierSine_ * carrierSine_);
        if (magnitude > 0.0f) {
            carrierCosine_ /= magnitude;
            carrierSine_ /= magnitude;
        }
        oscillatorNormalizeCount_ = 0;
    }

    constexpr float lowPassAlpha = 0.012f;
    lowPassI_ += lowPassAlpha * (mixedI - lowPassI_);
    lowPassQ_ += lowPassAlpha * (mixedQ - lowPassQ_);
    if (++decimationCount_ < kDecimation) return;
    decimationCount_ = 0;

    std::complex<float> sample(lowPassI_, lowPassQ_);
    for (auto& stage : filter_) {
        stage += 0.065f * (sample - stage);
        sample = stage;
    }
    // Try staggered bit boundaries. The two halves of a biphase symbol have opposite polarity.
    for (unsigned i = 0; i < timings_.size(); ++i) {
        const auto part = (symbolPart_ + i) % timings_.size();
        timings_[i].sum += part < timings_.size() / 2 ? sample : -sample;
    }
    symbolPhase_ += timings_.size() * kRdsBitRate / kDecodedSampleRate;
    if (symbolPhase_ < 1) return;
    symbolPhase_ -= 1;
    symbolPart_ = (symbolPart_ + 1) % timings_.size();
    auto& timing = timings_[(timings_.size() - symbolPart_) % timings_.size()];
    processBit(timing, (timing.sum * std::conj(timing.previous)).real() < 0);
    timing.previous = timing.sum;
    timing.sum = {};
}

void RdsDecoder::reset() {
    carrierCosine_ = 1.0f;
    carrierSine_ = 0.0f;
    timings_ = {};
    filter_ = {};
    lowPassI_ = lowPassQ_ = 0.0f;
    decimationCount_ = 0;
    oscillatorNormalizeCount_ = 0;
    symbolPhase_ = 0.0;
    symbolPart_ = 0;
    programmeId_ = 0;
    clearStation();
    std::lock_guard<std::mutex> lock(textMutex_);
    publishedText_.clear();
}

void RdsDecoder::clearStation() {
    tagGroup_ = -1;
    tags_ = 0;
    clock_.clear();
    frequencies_.clear();
    pendingFrequencies_.clear();
    frequencyCount_ = 0;
    skipFrequency_ = false;
    programmeService_.fill(' ');
    radioText_.fill(' ');
    programmeServiceSegments_ = 0;
    radioTextSegments_ = 0;
    radioTextVersion_ = -1;
    radioTextAB_ = -1;
    programmeServiceLabel_.clear();
    radioTextLabel_.clear();
}

std::string RdsDecoder::text() const {
    std::lock_guard<std::mutex> lock(textMutex_);
    return publishedText_;
}

void RdsDecoder::processBit(Timing& timing, bool bit) {
    auto& blocks = timing.blocks;
    for (auto& block : blocks) {
        const bool carry = (block >> 25) != 0;
        block = ((block << 1) | static_cast<unsigned>(bit)) & 0x03ffffff;
        bit = carry;
    }
    if (syndrome(blocks[0]) != kOffsetD || syndrome(blocks[2]) != kOffsetB ||
        syndrome(blocks[3]) != kOffsetA) return;
    const unsigned b = blocks[2] >> 10;
    const unsigned pi = blocks[3] >> 10;
    if (syndrome(blocks[1]) != ((b & 0x800) ? kOffsetCPrime : kOffsetC)) return;
    if (pi != programmeId_) clearStation();
    programmeId_ = pi;
    programmeType_ = (b >> 5) & 31;
    processGroup(b, blocks[1] >> 10, blocks[0] >> 10);
    updateText();
}

void RdsDecoder::alternativeFrequency(unsigned code) {
    if (skipFrequency_) {
        skipFrequency_ = false;
    } else if (code == 250) {
        skipFrequency_ = true;
    } else if (code >= 224 && code <= 249) {
        frequencyCount_ = code - 224;
        pendingFrequencies_.clear();
        if (!frequencyCount_) frequencies_.clear();
    } else if (code >= 1 && code <= 204 && frequencyCount_) {
        pendingFrequencies_.insert(code);
        if (pendingFrequencies_.size() == frequencyCount_) frequencies_ = pendingFrequencies_;
    }
}

void RdsDecoder::processGroup(std::uint16_t blockB, std::uint16_t blockC, std::uint16_t blockD) {
    const unsigned int groupType = (blockB >> 12) & 0x0FU;
    const bool versionB = ((blockB >> 11) & 1U) != 0;
    if (groupType == 0) {
        if (!versionB) {
            alternativeFrequency(blockC >> 8);
            alternativeFrequency(blockC & 255);
        }
        const unsigned int segment = blockB & 0x03U;
        programmeService_[segment * 2] = displayCharacter(static_cast<std::uint8_t>(blockD >> 8));
        programmeService_[segment * 2 + 1] = displayCharacter(static_cast<std::uint8_t>(blockD));
        programmeServiceSegments_ |= static_cast<std::uint8_t>(1U << segment);
        if (programmeServiceSegments_ == 0x0FU) {
            programmeServiceLabel_.assign(programmeService_.begin(), programmeService_.end());
            while (!programmeServiceLabel_.empty() && programmeServiceLabel_.back() == ' ') {
                programmeServiceLabel_.pop_back();
            }
        }
        return;
    }

    if (groupType == 3 && !versionB && blockD == 0x4bd7) {
        tagGroup_ = blockB & 31;
    } else if (groupType == 4 && !versionB) {
        const int day = ((blockB & 3) << 15) | (blockC >> 1);
        const int hour = ((blockC & 1) << 4) | (blockD >> 12);
        const int minute = (blockD >> 6) & 63;
        const int offset = (blockD & 31) * ((blockD & 32) ? -30 : 30);
        if (hour > 23 || minute > 59 || day < 40587) return;
        const std::time_t local = (day - 40587) * 86400LL + (hour * 60 + minute + offset) * 60;
        std::tm date{};
        char formatted[32];
        if (!gmtime_s(&date, &local) && std::strftime(formatted, sizeof formatted, "%Y-%m-%d %H:%M", &date))
            clock_ = formatted;
    } else if (!versionB && (blockB >> 11) == tagGroup_) {
        tags_ = (std::uint64_t(blockB & 31) << 32) | (unsigned(blockC) << 16) | blockD;
    }
    if (groupType != 2) return;
    const int version = versionB ? 1 : 0;
    const int textAB = (blockB >> 4) & 1U;
    if (radioTextVersion_ != version || radioTextAB_ != textAB) {
        if (radioTextVersion_ != -1) tags_ = 0;
        radioTextLabel_.clear();
        radioText_.fill(' ');
        radioTextSegments_ = 0;
        radioTextVersion_ = version;
        radioTextAB_ = textAB;
    }
    const unsigned int segment = blockB & 0x0FU;
    const unsigned int charsPerSegment = versionB ? 2U : 4U;
    const unsigned int offset = segment * charsPerSegment;
    if (!versionB) {
        radioText_[offset] = displayCharacter(static_cast<std::uint8_t>(blockC >> 8));
        radioText_[offset + 1] = displayCharacter(static_cast<std::uint8_t>(blockC));
        radioText_[offset + 2] = displayCharacter(static_cast<std::uint8_t>(blockD >> 8));
        radioText_[offset + 3] = displayCharacter(static_cast<std::uint8_t>(blockD));
    } else {
        radioText_[offset] = displayCharacter(static_cast<std::uint8_t>(blockD >> 8));
        radioText_[offset + 1] = displayCharacter(static_cast<std::uint8_t>(blockD));
    }
    radioTextSegments_ |= static_cast<std::uint16_t>(1U << segment);
    unsigned contiguous = 0;
    while (contiguous < 16 && (radioTextSegments_ & (1u << contiguous))) ++contiguous;
    std::string candidate(radioText_.data(), contiguous * charsPerSegment);
    const auto carriageReturn = candidate.find('\r');
    if (carriageReturn != std::string::npos) candidate.resize(carriageReturn);
    while (!candidate.empty() && candidate.back() == ' ') candidate.pop_back();
    radioTextLabel_ = std::move(candidate);
}

void RdsDecoder::updateText() {
    std::string artist, title;
    auto tag = [&](unsigned type, unsigned start, unsigned length) {
        if (start + length > radioTextLabel_.size()) return;
        if (type == 4) artist = radioTextLabel_.substr(start, length);
        if (type == 1) title = radioTextLabel_.substr(start, length);
    };
    if (tags_ & (1ULL << 35)) {
        tag((tags_ >> 29) & 63, (tags_ >> 23) & 63, ((tags_ >> 17) & 63) + 1);
        tag((tags_ >> 11) & 63, (tags_ >> 5) & 63, (tags_ & 31) + 1);
    }
    std::ostringstream fields;
    fields << std::uppercase << std::hex << std::setw(4) << std::setfill('0') << programmeId_ << std::dec
           << '\t' << utf8Text(programmeServiceLabel_) << '\t' << utf8Text(radioTextLabel_)
           << '\t' << utf8Text(artist) << '\t' << utf8Text(title)
           << '\t' << programmeType_ << '\t' << clock_ << '\t';
    for (auto code : frequencies_) {
        if (code != *frequencies_.begin()) fields << ", ";
        fields << (875 + code) / 10 << '.' << (875 + code) % 10;
    }
    std::lock_guard<std::mutex> lock(textMutex_);
    publishedText_ = fields.str();
}

std::uint16_t RdsDecoder::syndrome(std::uint32_t codeword) {
    for (int bit = 25; bit >= 10; --bit) {
        if ((codeword & (1U << bit)) != 0) codeword ^= 0x5B9U << (bit - 10);
    }
    return static_cast<std::uint16_t>(codeword & 0x03FFU);
}

char RdsDecoder::displayCharacter(std::uint8_t value) {
    if (value == 0x0D) return '\r';
    return value >= 0x20 ? static_cast<char>(value) : ' ';
}

}