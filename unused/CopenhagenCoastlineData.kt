package org.example.radio

object CopenhagenCoastlineData {
    val COPENHAGEN_CENTER_LAT = 55.68
    val COPENHAGEN_CENTER_LON = 12.65

    val LANDMASSES = listOf(
        // 1. Zealand (Sjælland East & North Coast)
        CoastlinePolygon(
            name = "Zealand",
            points = listOf(
                GeoPoint(56.14, 12.28), // Gilleleje / Nakkehoved
                GeoPoint(56.09, 12.46), // Hornbæk
                GeoPoint(56.04, 12.62), // Helsingør / Kronborg Castle
                GeoPoint(55.96, 12.56), // Humlebæk
                GeoPoint(55.88, 12.55), // Rungsted
                GeoPoint(55.83, 12.58), // Vedbæk
                GeoPoint(55.78, 12.59), // Bellevue / Klampenborg
                GeoPoint(55.73, 12.58), // Tuborg / Hellerup
                GeoPoint(55.69, 12.60), // Langelinie / Copenhagen Harbour entrance
                GeoPoint(55.67, 12.59), // Nyhavn / Inderhavnen
                GeoPoint(55.64, 12.54), // Sydhavnen / Sluseholmen
                GeoPoint(55.61, 12.47), // Avedøre Holme
                GeoPoint(55.60, 12.39), // Ishøj Strand
                GeoPoint(55.53, 12.23), // Solrød Strand
                GeoPoint(55.45, 12.19), // Køge Harbour
                GeoPoint(55.33, 12.35), // Rødvig / Stevns
                GeoPoint(55.25, 12.44), // Stevns Klint lighthouse
                GeoPoint(55.17, 12.25), // Faxe Ladeplads
                GeoPoint(55.15, 11.85), // Vordingborg direction (inland boundary)
                GeoPoint(55.40, 11.75), // Ringsted inland
                GeoPoint(55.65, 12.00), // Roskilde Fjord
                GeoPoint(55.95, 12.25), // Hillerød inland
                GeoPoint(56.14, 12.28), // Close loop
            )
        ),

        // 2. Amager Island
        CoastlinePolygon(
            name = "Amager",
            points = listOf(
                GeoPoint(55.67, 12.59), // Islands Brygge / Langebro
                GeoPoint(55.68, 12.61), // Margretheholm / Refshaleøen
                GeoPoint(55.65, 12.65), // Kastrup / Strandparken
                GeoPoint(55.62, 12.67), // Copenhagen Airport / CPH
                GeoPoint(55.59, 12.68), // Dragør Harbour
                GeoPoint(55.53, 12.60), // Aflandshage (South tip)
                GeoPoint(55.55, 12.54), // Kalvebod Fælled
                GeoPoint(55.62, 12.54), // Sjællandsbroen
                GeoPoint(55.67, 12.59), // Close loop
            )
        ),

        // 3. Sweden / Skåne Coast (Kullen to Trelleborg)
        CoastlinePolygon(
            name = "Sweden (Skåne)",
            points = listOf(
                GeoPoint(56.28, 12.55), // Kullen (Kullaberg)
                GeoPoint(56.20, 12.56), // Höganäs
                GeoPoint(56.12, 12.63), // Domsten
                GeoPoint(56.05, 12.69), // Helsingborg Harbour
                GeoPoint(55.98, 12.77), // Ålabodarna
                GeoPoint(55.87, 12.82), // Landskrona
                GeoPoint(55.76, 12.90), // Barsebäck
                GeoPoint(55.67, 13.06), // Lomma
                GeoPoint(55.61, 12.97), // Malmö Western Harbour / Turning Torso
                GeoPoint(55.58, 12.93), // Limhamn / Öresund Link landfall
                GeoPoint(55.52, 12.92), // Klagshamn
                GeoPoint(55.39, 12.83), // Skanör
                GeoPoint(55.38, 12.84), // Falsterbo peninsula
                GeoPoint(55.37, 13.15), // Trelleborg
                GeoPoint(55.35, 13.50), // Ystad direction (east boundary)
                GeoPoint(56.30, 13.50), // Inland East boundary
                GeoPoint(56.28, 12.55), // Close loop
            )
        ),

        // 4. Saltholm Island
        CoastlinePolygon(
            name = "Saltholm",
            points = listOf(
                GeoPoint(55.655, 12.750),
                GeoPoint(55.645, 12.775),
                GeoPoint(55.620, 12.760),
                GeoPoint(55.625, 12.735),
                GeoPoint(55.645, 12.730),
                GeoPoint(55.655, 12.750),
            )
        ),

        // 5. Ven Island (Hven)
        CoastlinePolygon(
            name = "Ven",
            points = listOf(
                GeoPoint(55.915, 12.695),
                GeoPoint(55.908, 12.675),
                GeoPoint(55.900, 12.690),
                GeoPoint(55.905, 12.725),
                GeoPoint(55.915, 12.730),
                GeoPoint(55.915, 12.695),
            )
        ),

        // 6. Peberholm Island
        CoastlinePolygon(
            name = "Peberholm",
            points = listOf(
                GeoPoint(55.605, 12.700),
                GeoPoint(55.602, 12.730),
                GeoPoint(55.585, 12.765),
                GeoPoint(55.580, 12.755),
                GeoPoint(55.598, 12.695),
                GeoPoint(55.605, 12.700),
            )
        ),
    )
}
