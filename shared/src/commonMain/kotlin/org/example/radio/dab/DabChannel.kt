package org.example.radio.dab

data class DabChannel(val id: String, val centerFrequencyMHz: Double)

val DAB_BAND_III_CHANNELS = listOf(
    DabChannel("5A", 174.928), DabChannel("5B", 176.640), DabChannel("5C", 178.352), DabChannel("5D", 180.064),
    DabChannel("6A", 181.936), DabChannel("6B", 183.648), DabChannel("6C", 185.360), DabChannel("6D", 187.072),
    DabChannel("7A", 188.928), DabChannel("7B", 190.640), DabChannel("7C", 192.352), DabChannel("7D", 194.064),
    DabChannel("8A", 195.936), DabChannel("8B", 197.648), DabChannel("8C", 199.360), DabChannel("8D", 201.072),
    DabChannel("9A", 202.928), DabChannel("9B", 204.640), DabChannel("9C", 206.352), DabChannel("9D", 208.064),
    DabChannel("10A", 209.936), DabChannel("10B", 211.648), DabChannel("10C", 213.360), DabChannel("10D", 215.072),
    DabChannel("11A", 216.928), DabChannel("11B", 218.640), DabChannel("11C", 220.352), DabChannel("11D", 222.064),
    DabChannel("12A", 223.936), DabChannel("12B", 225.648), DabChannel("12C", 227.360), DabChannel("12D", 229.072),
    DabChannel("13A", 230.784), DabChannel("13B", 232.496), DabChannel("13C", 234.208), DabChannel("13D", 235.776),
    DabChannel("13E", 237.488), DabChannel("13F", 239.200),
)

fun dabChannelForFrequency(frequencyMHz: Double): DabChannel? =
    DAB_BAND_III_CHANNELS.firstOrNull { kotlin.math.abs(it.centerFrequencyMHz - frequencyMHz) <= 0.05 }
