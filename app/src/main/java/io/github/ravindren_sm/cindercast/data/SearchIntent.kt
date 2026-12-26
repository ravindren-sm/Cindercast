package io.github.ravindren_sm.cindercast.data

/**
 * What a phrase such as "hindi movies", "tamil comedy" or "frozen in hindi" asks for. The portal only compares names, so it
 * answers such phrases with nothing or with unrelated titles. [rest] is what is left once the known words are taken out: empty
 * means the viewer described a kind of title, otherwise it is the name to look for. Plain Kotlin, tested without Android.
 */
data class SearchIntent(val rest: String, val languages: Set<String>, val genres: Set<String>, val kind: SavedKind, val newest: Boolean) {
    /** The viewer described what they want instead of naming a title. */
    val describes: Boolean get() = rest.isEmpty()

    /** For the results line: "Hindi comedy movies". */
    fun label(): String = listOf(
        languages.joinToString(" and "), genres.joinToString(" and ") { it.lowercase() },
        when (kind) { SavedKind.MOVIES -> "movies"; SavedKind.SHOWS -> "shows"; SavedKind.BOTH -> "titles" },
    ).filter { it.isNotEmpty() }.joinToString(" ").replaceFirstChar { it.uppercase() }

    companion object {
        private val LANGUAGES = SearchFilters.LANGUAGE_NAMES.associateBy { it.lowercase() } +
            mapOf("bollywood" to "Hindi", "hollywood" to "English", "tollywood" to "Telugu", "kollywood" to "Tamil", "mollywood" to "Malayalam")
        private val MOVIES = setOf("movie", "movies", "film", "films")
        private val SHOWS = setOf("show", "shows", "series", "serial", "serials", "sitcom", "sitcoms")
        private val GENRES = mapOf(
            "comedy" to "Comedy", "comedies" to "Comedy", "sitcom" to "Comedy", "sitcoms" to "Comedy", "horror" to "Horror", "action" to "Action", "drama" to "Drama", "dramas" to "Drama",
            "thriller" to "Thriller", "thrillers" to "Thriller", "romance" to "Romance", "romantic" to "Romance", "cartoon" to "Animation", "cartoons" to "Animation",
            "animated" to "Animation", "animation" to "Animation", "kids" to "Family", "children" to "Family", "childrens" to "Family", "family" to "Family",
            "adventure" to "Adventure", "crime" to "Crime", "fantasy" to "Fantasy", "mystery" to "Mystery", "documentary" to "Documentary", "documentaries" to "Documentary",
            "scifi" to "Sci-Fi", "sci-fi" to "Sci-Fi",
        )
        private val NEWEST = setOf("new", "newest", "latest", "recent")
        private val FILLER = setOf("in", "best", "top", "good", "all", "tv", "web", "language", "dubbed", "dub")
        /** On their own these are more likely a wish than a title; "Family" or "Crime" alone may be a name. */
        private val ALONE = setOf("comedy", "comedies", "horror", "cartoon", "cartoons", "sitcoms", "documentaries", "thrillers")

        /** Null when the text holds no language, kind or genre word, or nothing but words too vague to act on. */
        fun parse(query: String): SearchIntent? {
            val words = SearchRanking.normalize(query).replace("sci fi", "sci-fi").split(' ').filter { it.isNotEmpty() }
            val languages = LinkedHashSet<String>(); val genres = LinkedHashSet<String>(); val rest = mutableListOf<String>(); val filler = mutableListOf<String>()
            var movies = false; var shows = false; var newest = false
            for (w in words) when {
                w in LANGUAGES -> languages += LANGUAGES.getValue(w)
                w in MOVIES -> movies = true
                w in SHOWS || w in GENRES -> { if (w in SHOWS) shows = true; GENRES[w]?.let { genres += it } }
                w in NEWEST -> { newest = true; filler += w }
                w in FILLER -> filler += w
                else -> rest += w
            }
            if (languages.isEmpty() && genres.isEmpty() && !movies && !shows) return null
            val kind = when { movies && !shows -> SavedKind.MOVIES; shows && !movies -> SavedKind.SHOWS; else -> SavedKind.BOTH }
            if (rest.isEmpty()) {
                if (languages.isEmpty() && genres.isEmpty()) return null
                if (words.size == 1 && languages.isEmpty() && words[0] !in ALONE) return null
                return SearchIntent("", languages, genres, kind, newest)
            }
            // A name with a hint: take out only the language and kind words. Genre and small words may belong to the name ("Family Man", "Man in Black").
            val name = words.filter { it !in LANGUAGES && it !in MOVIES && it !in SHOWS && it != "dubbed" && it != "dub" }.dropLastWhile { it == "in" || it == "tv" || it == "web" }.joinToString(" ")
            if (name.length < SearchRanking.MIN_QUERY || name == words.joinToString(" ")) return null
            return SearchIntent(name, languages, emptySet(), kind, newest = false)
        }
    }
}
