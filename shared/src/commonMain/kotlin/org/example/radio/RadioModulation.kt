package org.example.radio

enum class RadioModulation(val nativeCode: Int, val label: String) {
    WIDE_FM(0, "Wide FM"),
    AM(1, "AM"),
    NARROW_FM(2, "Narrow FM"),
    DAB_PLUS(-1, "DAB+"),
    USB(3,"USB");

    companion object {
        fun fromNativeCode(code: Int): RadioModulation = entries.firstOrNull { it.nativeCode == code } ?: WIDE_FM
    }
}