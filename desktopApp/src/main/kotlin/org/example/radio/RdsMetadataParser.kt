package org.example.radio

private val programmeTypes = listOf(
    "Unspecified", "News", "Current Affairs", "Information", "Sport", "Education", "Drama", "Culture",
    "Science", "Varied", "Pop Music", "Rock Music", "Easy Listening", "Light Classical", "Serious Classical",
    "Other Music", "Weather", "Finance", "Children's Programmes", "Social Affairs", "Religion", "Phone In",
    "Travel", "Leisure", "Jazz Music", "Country Music", "National Music", "Oldies Music", "Folk Music",
    "Documentary", "Alarm Test", "Alarm",
)

internal fun parseRds(payload: String): RdsMetadata? {
    val fields = payload.split('\t')
    if (fields.size != 8) return null
    val type = programmeTypes.getOrNull(fields[5].toIntOrNull() ?: return null) ?: return null
    return RdsMetadata(
        pi=fields[0],
        station=fields[1],
        radioText=fields[2],
        artist=fields[3],
        title=fields[4],
        programmeType=type,
        localTime=fields[6],
        alternativeFrequencies = fields[7])
}