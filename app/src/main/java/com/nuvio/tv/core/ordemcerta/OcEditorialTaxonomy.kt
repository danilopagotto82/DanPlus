package com.nuvio.tv.core.ordemcerta

/** Reviewed editorial IDs; no title/genre inference from franchise names at runtime. */
internal enum class OcEditorialCategory(val label: String, val subtitle: String, val ids: String) {
    HEROES("Heróis e multiversos", "Heróis, continuidades e realidades alternativas.", "marvel dc the-boys unbreakable"),
    ACTION("Ação e adrenalina", "Perseguições, confrontos e grandes sagas de ação.", "fast-furious john-wick death-race mad-max transformers kenshin-live-action"),
    SPY("Espionagem e operações secretas", "Agentes, missões e conspirações.", "bond bourne kingsman mission-impossible"),
    SPACE("Além das estrelas", "Galáxias, civilizações e ficção científica.", "star-wars star-trek stargate battlestar firefly dune doctor-who alien-predator apes matrix terminator x-files"),
    HORROR("Terror e sobrenatural", "Origens do medo, maldições e sobrevivência.", "american-horror coffin-joe conjuring exorcist final-destination friday-13 halloween insidious nightmare omen orphan ouija paranormal quiet-place saw texas-chainsaw the-thing tremors wrong-turn x-trilogy resident-evil walking-dead purge hannibal-lecter"),
    FANTASY("Mundos fantásticos", "Magia, lendas e grandes mundos imaginários.", "buffy dark-crystal middle-earth vampire-diaries westeros wizarding underworld"),
    CRIME("Crime e investigação", "Casos, mistérios e histórias do submundo.", "bosch breaking-bad criminal-minds csi dexter ncis power pretty-little-liars rookie sons-mayans twin-peaks wolf wolf-gimme-shelter justified orbita:timeline:chronology_c44d1496dc93422a82f8"),
    HISTORY("Épicos históricos", "Impérios, guerras, fronteiras e grandes épocas.", "deadwood last-kingdom spartacus vikings"),
    ANIME("Anime e grandes sagas", "Jornadas animadas, arcos e universos japoneses.", "bungo demon-slayer dragon-ball evangelion fullmetal ghost-shell gundam jujutsu konosuba my-hero naruto one-piece overlord pokemon steins-gate"),
    FAMILY("Animação e família", "Aventuras para todas as gerações.", "cars despicable shrek sonic toy-story"),
    COMEDY("Comédia e diversão", "Histórias leves e personagens inesquecíveis.", "big-bang cheers os-normais vai-que-cola ghostbusters"),
    LEGACY("Superação e legado", "Esporte, conquistas e histórias de transformação.", "rocky-creed karate-kid"),
    BRAZIL("Cinema brasileiro", "Filmes, séries e histórias do Brasil.", "cidade-de-deus cidade-dos-homens taina"),
    ADVENTURE("Aventura e descoberta", "Exploração, criaturas e mundos extraordinários.", "indiana-jones jurassic monsterverse mummy hunger-games"),
    DRAMA("Drama e grandes histórias", "Vida, profissão, família e relações humanas.", "911 good-wife greys suits yellowstone"),
    OTHER("A classificar", "Catálogos aguardando classificação editorial confirmada.", "");

    companion object {
        private val byId = buildMap<String, OcEditorialCategory> {
            for (category in OcEditorialCategory.entries) for (id in category.ids.split(' ').filter(String::isNotBlank)) {
                check(put(id, category) == null) { "Duplicate editorial ID: $id" }
            }
        }
        fun forId(id: String): OcEditorialCategory? = byId[id]
        fun classifiedIds(): Set<String> = byId.keys
    }
}

/** These IDs explicitly represent separate continuity maps, not one global chronology. */
private val ocContinuityMaps = setOf("marvel", "dc", "star-wars", "star-trek", "bond", "alien-predator",
    "halloween", "exorcist", "texas-chainsaw", "wrong-turn")

internal fun ocMenuPresentationPartition(id: String, hasRecommended: Boolean, journeyCount: Int): String =
    when {
        journeyCount <= 1 -> "single"
        id in ocContinuityMaps -> "multiple"
        hasRecommended -> "recommended"
        else -> "multiple"
    }
