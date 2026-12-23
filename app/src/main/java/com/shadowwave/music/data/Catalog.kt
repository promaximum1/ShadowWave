package com.shadowwave.music.data

/**
 * Original fictional catalog. Audio URLs point at SoundHelix sample MP3s as
 * placeholder audio only — replace [Track.streamUrl] values (or this whole
 * object) with your own catalog/backend. See README.
 */
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationLabel: String,
    val streamUrl: String,
    /** Seed for generated gradient artwork; no external images are used. */
    val artSeed: Int
)

data class PlaylistDef(
    val id: String,
    val title: String,
    val description: String,
    val trackIds: List<String>,
    val artSeed: Int
)

object Catalog {
    private fun song(n: Int) = "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-$n.mp3"

    val tracks: List<Track> = listOf(
        Track("t01", "Midnight Meridian", "Aria Vale", "Meridian", "4:12", song(1), 11),
        Track("t02", "Golden Hour Static", "Aria Vale", "Meridian", "3:48", song(2), 23),
        Track("t03", "Emerald Coastline", "The Cartographers", "Atlas of Small Hours", "5:01", song(3), 37),
        Track("t04", "Paper Satellites", "The Cartographers", "Atlas of Small Hours", "4:26", song(4), 41),
        Track("t05", "Velvet Circuit", "Noor & The Night Owls", "Circuitry", "3:57", song(5), 53),
        Track("t06", "Slow Voltage", "Noor & The Night Owls", "Circuitry", "4:44", song(6), 67),
        Track("t07", "Charcoal Skyline", "Dorian Ash", "Skyline Studies", "4:05", song(7), 71),
        Track("t08", "Ivory Towers", "Dorian Ash", "Skyline Studies", "3:39", song(8), 83),
        Track("t09", "Riverbend Reel", "Sana Qureshi Trio", "Riverbend", "5:22", song(9), 89),
        Track("t10", "Monsoon Postcard", "Sana Qureshi Trio", "Riverbend", "4:18", song(10), 97),
        Track("t11", "Analog Heart", "Felix Marlowe", "Tape Machines", "3:51", song(11), 103),
        Track("t12", "Rewind Summer", "Felix Marlowe", "Tape Machines", "4:33", song(12), 109),
        Track("t13", "Obsidian Bloom", "Layla Hart", "Bloom & Bone", "4:47", song(13), 113),
        Track("t14", "Gilded Thorns", "Layla Hart", "Bloom & Bone", "3:44", song(14), 127),
        Track("t15", "Northern Ledger", "The Cartographers", "Atlas of Small Hours", "4:58", song(15), 131),
        Track("t16", "Harbour Lights", "Aria Vale", "Meridian", "4:09", song(16), 137),
        Track("t17", "Copper Canyon", "Dorian Ash", "Skyline Studies", "4:21", song(1), 139),
        Track("t18", "Saffron Dusk", "Sana Qureshi Trio", "Riverbend", "5:07", song(2), 149),
        Track("t19", "Midnight Radio Club", "Noor & The Night Owls", "Circuitry", "3:36", song(3), 151),
        Track("t20", "Porcelain Moon", "Layla Hart", "Bloom & Bone", "4:52", song(4), 157),
        Track("t21", "Granite & Gold", "Felix Marlowe", "Tape Machines", "4:14", song(5), 163),
        Track("t22", "The Long Platform", "Aria Vale", "Meridian", "5:15", song(6), 167),
        Track("t23", "Verdigris", "The Cartographers", "Atlas of Small Hours", "4:02", song(7), 173),
        Track("t24", "Last Train to Abbottabad", "Sana Qureshi Trio", "Riverbend", "4:39", song(8), 179)
    )

    val playlists: List<PlaylistDef> = listOf(
        PlaylistDef(
            "pl-evening", "Evening Classics",
            "Slow gold for the end of the day.",
            listOf("t01", "t07", "t13", "t16", "t20", "t22"), 201
        ),
        PlaylistDef(
            "pl-drive", "Highway Atlas",
            "Maps, coastlines and long platforms.",
            listOf("t03", "t04", "t15", "t17", "t23", "t24"), 211
        ),
        PlaylistDef(
            "pl-focus", "Deep Focus Circuit",
            "Steady voltage for study sessions.",
            listOf("t05", "t06", "t11", "t12", "t19", "t21"), 223
        ),
        PlaylistDef(
            "pl-river", "Riverbend Sessions",
            "Trio recordings and monsoon postcards.",
            listOf("t09", "t10", "t18", "t24", "t02", "t14"), 227
        )
    )

    fun track(id: String): Track? = tracks.firstOrNull { it.id == id }
    fun playlist(id: String): PlaylistDef? = playlists.firstOrNull { it.id == id }

    fun search(query: String): List<Track> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return tracks
        return tracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
    }
}
