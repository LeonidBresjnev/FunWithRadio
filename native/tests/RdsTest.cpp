#include "RdsDecoder.h"
#include <cmath>
#include <iostream>

class Broadcast {
public:
    radio::RdsDecoder decoder;
    void group(unsigned b, unsigned c, unsigned d, unsigned pi = 0x9204) {
        block(pi, 0xfc);
        block(b, 0x198);
        block(c, b & 0x800 ? 0x350 : 0x168);
        block(d, 0x1b4);
    }
private:
    double phase = 0.28;
    double carrier = 1.47;
    double sign = 1;
    void block(unsigned data, unsigned offset) {
        unsigned crc = 0;
        for (int i = 15; i >= 0; --i) {
            const bool feedback = ((crc >> 9) ^ (data >> i)) & 1;
            crc = ((crc << 1) & 1023) ^ (feedback ? 0x1b9 : 0);
        }
        const unsigned bits = (data << 10) | (crc ^ offset);
        for (int i = 25; i >= 0; --i) {
            if (bits & (1u << i)) sign = -sign;
            while (phase < 1) {
                decoder.process(static_cast<float>(0.03 * sign * std::sin(6.283185307 * phase) * std::cos(carrier)
                    + 0.1 * std::sin(carrier / 3) + 0.5 * std::sin(carrier / 57)));
                carrier += 6.283185307 * 57000 / 2400000;
                phase += 1187.5 / 2400000;
            }
            phase -= 1;
        }
    }
};

int main() {
    Broadcast fm;
    fm.group(0, 0, 0);
    fm.group(0x140, 0xe219, 0x4452);
    fm.group(0x941, 0x9204, 0x2050);
    fm.group(0x142, 0x78cd, 0x3420);
    fm.group(0x143, 0, 0x2020);
    fm.group(0x2140, 0x4142, 0x4320);
    fm.group(0x2141, 0x5859, 0x5a0d);
    fm.group(0x3156, 0, 0x4bd7);
    const auto tags = (1ULL << 35) | (4ULL << 29) | (2ULL << 17) | (1ULL << 11) | (4ULL << 5) | 2;
    fm.group(0xb140 | (tags >> 32), (tags >> 16) & 65535, tags & 65535);
    fm.group(0x4140 | (60000 >> 15), (60000 * 2) & 65535, (12 << 12) | (30 << 6) | 2);
    fm.group(0x140, 0, 0x4452);
    std::cout << fm.decoder.text() << '\n';
    if (fm.decoder.text() != "9204\tDR P4\tABC XYZ\tABC\tXYZ\t10\t2023-02-25 13:30\t90.0, 99.5") return 1;
    fm.group(0x2160, 0x4e65, 0x770d, 0x1234);
    fm.group(0x160, 0, 0, 0x1234);
    std::cout << fm.decoder.text() << '\n';
    if (fm.decoder.text() != "1234\t\tNew\t\t\t11\t\t") return 2;
    fm.decoder.reset();
    return !fm.decoder.text().empty();
}