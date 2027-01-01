package org.example.radio.marine

import androidx.compose.ui.graphics.Color

enum class NavigationalStatus(val code: Int, val labelDa: String, val markerColor: Color) {
    UNDER_WAY_ENGINE(0, "Sejlende (motor)", Color(0xFF2E7D32)),
    AT_ANCHOR(1, "For anker", Color(0xFFEF6C00)),
    NOT_UNDER_COMMAND(2, "Ikke under kommando", Color(0xFFD32F2F)),
    RESTRICTED_MANOEUVRABILITY(3, "Begrænset manøvreevne", Color(0xFFD84315)),
    CONSTRAINED_BY_DRAUGHT(4, "Hæmmet af dybgang", Color(0xFFD84315)),
    MOORED(5, "Fortøjet", Color(0xFF546E7A)),
    AGROUND(6, "Grundstødt", Color(0xFFD32F2F)),
    FISHING(7, "Fisker", Color(0xFF7B1FA2)),
    UNDER_WAY_SAILING(8, "Sejlende (sejl)", Color(0xFF00838F)),
    RESERVED_9(9, "Reserveret (HSC)", Color(0xFF1565C0)),
    RESERVED_10(10, "Reserveret (WIG)", Color(0xFF1565C0)),
    TOWING_ASTERN(11, "Bugserer agter", Color(0xFF3949AB)),
    PUSHING_AHEAD(12, "Skubber / bugserer langs siden", Color(0xFF3949AB)),
    RESERVED_13(13, "Reserveret", Color(0xFF1565C0)),
    AIS_SART(14, "AIS-SART (Nødsender)", Color(0xFFD32F2F)),
    NOT_DEFINED(15, "Ikke defineret", Color(0xFF1565C0));

    companion object {
        fun fromCode(code: Int): NavigationalStatus {
            return entries.find { it.code == code } ?: NOT_DEFINED
        }

        fun colorForCode(code: Int?): Color {
            return if (code == null) NOT_DEFINED.markerColor else fromCode(code).markerColor
        }

        fun availableStatus(code: Int?): NavigationalStatus? {
            if (code == null || code == NOT_DEFINED.code) return null
            return fromCode(code)
        }
    }
}
