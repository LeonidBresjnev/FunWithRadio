package org.example.radio.marine

data class AisVessel(
    val mmsi: Long,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val speedKnots: Double = 0.0,
    val courseDegrees: Double = 0.0,
    val msgType: Int = 1,
    val vesselName: String? = null,
    val callSign: String? = null,
    val shipType: Int = 0,
    val destination: String? = null,
    val imoNumber: Long = 0L,
    val dimensionString: String? = null,
    val epfdFixType: Int = 0,
    val etaString: String? = null,
    val draughtMeters: Double = 0.0,
    val dte: Int = 0,
    val aisVersion: Int = 0,
    val channel: String? = null,
    val navStatus: Int? = null,
    val track: List<GeoPoint> = emptyList(),
)

fun getShipTypeDescription(shipType: Int): String = when (shipType) {
    0 -> "Not available"
    in 1..19 -> "Reserved for future use"
    20 -> "Wing in ground (WIG), all ships of this type"
    in 21..24 -> "Wing in ground (WIG), Hazardous category ${'A' + (shipType - 21)}"
    in 25..28 -> "Wing in ground (WIG), Reserved for future use"
    29 -> "Wing in ground (WIG), No additional information"
    30 -> "Fishing"
    31 -> "Towing"
    32 -> "Towing: length exceeds 200m or breadth exceeds 25m"
    33 -> "Dredging or underwater ops"
    34 -> "Diving ops"
    35 -> "Military ops"
    36 -> "Sailing"
    37 -> "Pleasure Craft"
    38, 39 -> "Reserved"
    40 -> "High speed craft (HSC), all ships of this type"
    in 41..44 -> "High speed craft (HSC), Hazardous category ${'A' + (shipType - 41)}"
    in 45..48 -> "High speed craft (HSC), Reserved for future use"
    49 -> "High speed craft (HSC), No additional information"
    50 -> "Pilot Vessel"
    51 -> "Search and Rescue vessel"
    52 -> "Tug"
    53 -> "Port Tender"
    54 -> "Anti-pollution equipment"
    55 -> "Law Enforcement"
    56, 57 -> "Spare - Local Vessel"
    58 -> "Medical Transport"
    59 -> "Noncombatant ship according to RR Resolution No. 18"
    60 -> "Passenger, all ships of this type"
    in 61..64 -> "Passenger, Hazardous category ${'A' + (shipType - 61)}"
    in 65..68 -> "Passenger, Reserved for future use"
    69 -> "Passenger, No additional information"
    70 -> "Cargo, all ships of this type"
    in 71..74 -> "Cargo, Hazardous category ${'A' + (shipType - 71)}"
    in 75..78 -> "Cargo, Reserved for future use"
    79 -> "Cargo, No additional information"
    80 -> "Tanker, all ships of this type"
    in 81..84 -> "Tanker, Hazardous category ${'A' + (shipType - 81)}"
    in 85..88 -> "Tanker, Reserved for future use"
    89 -> "Tanker, No additional information"
    90 -> "Other Type, all ships of this type"
    in 91..94 -> "Other Type, Hazardous category ${'A' + (shipType - 91)}"
    in 95..98 -> "Other Type, Reserved for future use"
    99 -> "Other Type, No additional information"
    else -> "Not available"
}


fun parseAisVessel(message: String?): AisVessel? {
    if (message.isNullOrBlank()) return null
    val mmsiMatch = Regex("""MMSI:\s*(\d+)""").find(message) ?: return null
    val mmsi = mmsiMatch.groupValues[1].toLongOrNull() ?: return null

    val posMatch = Regex("""Pos:\s*([\d.]+)°([NS]),\s*([\d.]+)°([EW])""").find(message)
    val speedMatch = Regex("""Speed:\s*([\d.]+)\s*kts""").find(message)
    val courseMatch = Regex("""Course:\s*([\d.]+)°""").find(message)
    val typeMatch = Regex("""Type\s*(\d+)""").find(message)
    val nameMatch = Regex("""Name:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val callMatch = Regex("""Call:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val shipTypeMatch = Regex("""Type:\s*(\d+)""").find(message)
    val destMatch = Regex("""Dest:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val imoMatch = Regex("""IMO:\s*(\d+)""").find(message)
    val dimMatch = Regex("""Dim:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val epfdMatch = Regex("""EPFD:\s*(\d+)""").find(message)
    val etaMatch = Regex("""ETA:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val draughtMatch = Regex("""Draught:\s*([\d.]+)m""").find(message)
    val dteMatch = Regex("""DTE:\s*(\d+)""").find(message)
    val verMatch = Regex("""Ver:\s*(\d+)""").find(message)
    val channelMatch = Regex("""Ch:\s*(.*?)(?:\s+[|/]\s+|$)""").find(message)
    val navStatusMatch = Regex("""NavStatus:\s*(\d+)""").find(message)

    val latVal = posMatch?.groupValues?.get(1)?.toDoubleOrNull()
    val latDir = posMatch?.groupValues?.get(2)
    val lat = if (latVal != null) (if (latDir == "S") -latVal else latVal) else 0.0

    val lonVal = posMatch?.groupValues?.get(3)?.toDoubleOrNull()
    val lonDir = posMatch?.groupValues?.get(4)
    val lon = if (lonVal != null) (if (lonDir == "W") -lonVal else lonVal) else 0.0

    val speed = speedMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
    val course = courseMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
    val msgType = typeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 1
    val vesselName = nameMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val callSign = callMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val shipType = shipTypeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val rawDestination = destMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val destination = AisDestinationResolver.resolveDestination(rawDestination)
    val imoNumber = imoMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val dimensionString = dimMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val epfdFixType = epfdMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val etaString = etaMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val draughtMeters = draughtMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
    val dte = dteMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val aisVersion = verMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val channel = channelMatch?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() && it != "-" }
    val navStatus = navStatusMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..15 }
    val initialTrack = if (lat != 0.0 || lon != 0.0) listOf(GeoPoint(lat, lon)) else emptyList()

    return AisVessel(
        mmsi = mmsi,
        latitude = lat,
        longitude = lon,
        speedKnots = speed,
        courseDegrees = course,
        msgType = msgType,
        vesselName = vesselName,
        callSign = callSign,
        shipType = shipType,
        destination = destination,
        imoNumber = imoNumber,
        dimensionString = dimensionString,
        epfdFixType = epfdFixType,
        etaString = etaString,
        draughtMeters = draughtMeters,
        dte = dte,
        aisVersion = aisVersion,
        channel = channel,
        navStatus = navStatus,
        track = initialTrack,
    )
}
