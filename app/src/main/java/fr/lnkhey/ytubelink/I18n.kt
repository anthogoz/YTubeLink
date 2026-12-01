package fr.lnkhey.ytubelink

import java.util.Locale

/**
 * App languages: English (default) and French.
 *
 * Messages shown to the user go through [t]. During a web request, the
 * language is the one of the page that made it (header X-YTL-Lang, see
 * WebServer), so each party guest reads messages in their own language.
 * Elsewhere (notification, share menu…) it is the app language: the
 * "lang" setting, or the phone's language when set to "auto".
 *
 * The web interface has its own strings in assets/web/i18n.js.
 */
object I18n {
    private val requestLang = ThreadLocal<String?>()

    /** Runs [block] with the language of a web request ("en", "fr", or anything else = app language). */
    fun <T> withLang(lang: String?, block: () -> T): T {
        val previous = requestLang.get()
        requestLang.set(normalize(lang))
        try {
            return block()
        } finally {
            requestLang.set(previous)
        }
    }

    fun normalize(lang: String?): String? = when {
        lang == null -> null
        lang.startsWith("fr", ignoreCase = true) -> "fr"
        lang.startsWith("en", ignoreCase = true) -> "en"
        else -> null
    }

    /** Language of the app itself: the setting, or the phone's. */
    fun appLang(): String = when (Settings.lang) {
        "en" -> "en"
        "fr" -> "fr"
        else -> if (Locale.getDefault().language == "fr") "fr" else "en"
    }

    fun lang(): String = requestLang.get() ?: appLang()

    /** Text for [key] in the current language, with [args] filled in (String.format). */
    fun t(key: String, vararg args: Any?): String {
        val table = if (lang() == "fr") FR else EN
        val text = table[key] ?: EN[key] ?: key
        return if (args.isEmpty()) text else String.format(Locale.ROOT, text, *args)
    }

    val EN: Map<String, String> = mapOf(
        // Settings
        "radio_on" to "Radio mode on",
        "radio_off" to "Radio mode off",
        "fair_on" to "Fair queue on",
        "fair_off" to "Fair queue off",
        "guest_rights_changed" to "Guest rights changed",
        "wifi_name_needed" to "Type the name of the Wi-Fi",
        "wifi_password_short" to "A Wi-Fi password has at least 8 characters",
        "wifi_saved" to "Wi-Fi saved: guests can scan it",
        "wifi_removed" to "Wi-Fi removed",
        "sponsorblock_on" to "SponsorBlock on",
        "sponsorblock_off" to "SponsorBlock off",
        "autolaunch_on" to "Automatic relaunch on",
        "autolaunch_off" to "Automatic relaunch off",
        "captions_always_off" to "Subtitles always off",
        "captions_left_to_tv" to "Subtitles left to the TV",
        "subtitles_on" to "Subtitles: %s",
        "subtitles_off" to "Subtitles off",
        "no_subtitles" to "This video has no subtitles",
        "tile_playing" to "Playing",
        "undone" to "Undone",
        "speed_changed" to "Speed: %s",
        "speed_unsupported" to "The TV didn't change the speed: this YouTube app may not allow it (youtube.com/tv doesn't)",
        "playlist_edited" to "Playlist \"%s\" saved",
        "playlist_name_taken" to "Another playlist is already called \"%s\"",
        "playlist_now_empty" to "The playlist would be empty: delete it instead",
        "update_failed" to "The update failed: %s",
        "update_cancelled" to "Update cancelled",
        "repeat_off" to "Repeat off",
        "repeat_all" to "Repeat the queue",
        "repeat_one" to "Repeat this song",
        "queue_shuffled" to "Queue shuffled",
        "nothing_to_shuffle" to "Not enough upcoming songs to shuffle",
        "undo_too_late" to "Too late to undo",
        "removed_from_queue" to "Removed from the queue",
        "tile_paused" to "Paused",
        "updates_on" to "Update check on",
        "updates_off" to "Update check off",
        "update_available" to "Version %s is available: see Settings",
        "up_to_date" to "You have the latest version (%s)",
        "history_cleared" to "History cleared",
        "language_changed" to "Language changed",
        "unknown_setting" to "Unknown setting",
        // Saved playlists
        "playlist_name_needed" to "Give the playlist a name",
        "queue_empty_nothing_to_save" to "The queue is empty: nothing to save",
        "playlist_updated" to "\"%s\" updated (%d videos)",
        "playlist_saved" to "\"%s\" saved (%d videos)",
        "playlist_deleted" to "Playlist deleted",
        "playlist_not_found" to "Playlist not found",
        "playlist_empty_or_missing" to "Playlist empty or not found",
        "from_playlist" to " from \"%s\"",
        // Adding videos
        "link_not_recognized" to "YouTube link not recognized",
        "pair_tv_first" to "Pair your TV in YTubeLink first",
        "importing_playlist" to "Importing the playlist…",
        "import_failed" to "Import failed: %s",
        "playing_on_tv" to "Playing on the TV",
        "plays_next" to "Will play right after",
        "added_in_turn" to "Added: will play in turn (#%d in line)",
        "added_at_end" to "Added to the end of the queue",
        "video_added" to "%d video added",
        "videos_added" to "%d videos added",
        "and_playing_on_tv" to ", playing on the TV",
        "queue_cleared" to "Queue cleared",
        "remove_own_only" to "You can only remove the videos you added",
        // YouTube
        "suggestions_unavailable" to "YouTube suggestions unavailable",
        "search_failed" to "YouTube search failed",
        "type_something" to "Type something to search",
        "youtube_video" to "YouTube video",
        // TV
        "pair_code_invalid" to "Invalid TV code: it must have 12 digits",
        "pair_code_unknown" to "Unknown or expired code: show a new code on the TV",
        "pair_failed" to "Pairing failed",
        "youtube_unexpected_answer" to "Unexpected answer from YouTube",
        "youtube_incomplete_answer" to "Incomplete answer from YouTube",
        "tv_paired" to "%s paired",
        "tv_removed" to "TV removed",
        "tv_renamed" to "TV renamed",
        "tv_name_needed" to "Give the TV a name",
        "tv_not_found" to "TV not found",
        "tv_address_unknown" to "Unknown TV address",
        "tv_no_answer" to "The TV didn't answer",
        "youtube_launching" to "YouTube is starting on the TV…",
        "no_tv" to "No TV paired",
        "connecting_to" to "Connecting to %s…",
        "youtube_closed_on" to "%s: YouTube app closed?",
        "nothing_playing" to "Nothing playing",
        "unknown_key" to "Unknown key",
        "autoplay_unsupported" to "This TV doesn't let you change autoplay",
        "autoplay_on" to "TV autoplay on",
        "autoplay_off" to "TV autoplay off",
        "no_ad" to "No ad playing",
        "remote_ios" to "YouTube app (iPhone, iPad)",
        "remote_android" to "YouTube app (Android)",
        "remote_browser" to "browser",
        // Party mode
        "party_already_on" to "Party mode is already on",
        "party_needs_wifi" to "Connect the phone to Wi-Fi first (or turn on its hotspot)",
        "party_start_failed" to "Couldn't start party mode: %s",
        "party_on" to "Party mode on",
        "party_off" to "Party mode off",
        "party_wifi_lost" to "The phone is no longer connected to Wi-Fi",
        "party_closed" to "Party mode ended or was restarted: scan the QR code again.",
        "owner_only" to "Only the app owner can do this",
        "not_allowed" to "The host didn't allow this",
        "guest_not_found" to "This guest is no longer here",
        "guest_now_admin" to "%s is now admin",
        "guest_not_admin" to "%s is no longer admin",
        "vote_counted" to "Vote counted: %d of %d to skip",
        "vote_already" to "You already voted (%d of %d)",
        "vote_skipped" to "Majority reached: next song",
        "not_in_queue" to "This song is no longer in the queue",
        "like_upcoming_only" to "Only upcoming songs can be liked",
        "like_own" to "You can't like your own song",
        "like_already" to "You already liked this song",
        "like_moved" to "Liked: the song moves up",
        "like_counted" to "Liked",
        "invite_to_party" to "Invite to the party",
        // Errors
        "bad_request" to "Invalid request",
        "error" to "Error: %s",
        "unknown_route" to "Unknown route: %s",
        "unknown_action" to "Unknown action",
        "request_too_big" to "Request too big",
        // Android (dialogs, notification)
        "ok" to "OK",
        "yes" to "Yes",
        "cancel" to "Cancel",
        "notif_channel" to "Playing on the TV",
        "previous" to "Previous",
        "play" to "Play",
        "pause" to "Pause",
        "next" to "Next",
        "quit" to "Quit",
    )

    val FR: Map<String, String> = mapOf(
        // Réglages
        "radio_on" to "Mode radio activé",
        "radio_off" to "Mode radio désactivé",
        "fair_on" to "File équitable activée",
        "fair_off" to "File équitable désactivée",
        "guest_rights_changed" to "Droits des invités modifiés",
        "wifi_name_needed" to "Tape le nom du Wi-Fi",
        "wifi_password_short" to "Un mot de passe Wi-Fi a au moins 8 caractères",
        "wifi_saved" to "Wi-Fi enregistré : les invités peuvent le scanner",
        "wifi_removed" to "Wi-Fi retiré",
        "sponsorblock_on" to "SponsorBlock activé",
        "sponsorblock_off" to "SponsorBlock désactivé",
        "autolaunch_on" to "Relance automatique activée",
        "autolaunch_off" to "Relance automatique désactivée",
        "captions_always_off" to "Sous-titres toujours coupés",
        "captions_left_to_tv" to "Sous-titres laissés à la TV",
        "subtitles_on" to "Sous-titres : %s",
        "subtitles_off" to "Sous-titres coupés",
        "no_subtitles" to "Cette vidéo n'a pas de sous-titres",
        "tile_playing" to "En lecture",
        "undone" to "Annulé",
        "speed_changed" to "Vitesse : %s",
        "speed_unsupported" to "La TV n'a pas changé de vitesse : son appli YouTube ne le permet peut-être pas (youtube.com/tv ne le permet pas)",
        "playlist_edited" to "Playlist « %s » enregistrée",
        "playlist_name_taken" to "Une autre playlist s'appelle déjà « %s »",
        "playlist_now_empty" to "La playlist serait vide : supprime-la plutôt",
        "update_failed" to "La mise à jour a échoué : %s",
        "update_cancelled" to "Mise à jour annulée",
        "repeat_off" to "Répétition désactivée",
        "repeat_all" to "Répéter la file",
        "repeat_one" to "Répéter ce titre",
        "queue_shuffled" to "File mélangée",
        "nothing_to_shuffle" to "Pas assez de titres à venir pour mélanger",
        "undo_too_late" to "Trop tard pour annuler",
        "removed_from_queue" to "Retiré de la file",
        "tile_paused" to "En pause",
        "updates_on" to "Recherche de mises à jour activée",
        "updates_off" to "Recherche de mises à jour désactivée",
        "update_available" to "La version %s est disponible : voir Paramètres",
        "up_to_date" to "Tu as la dernière version (%s)",
        "history_cleared" to "Historique effacé",
        "language_changed" to "Langue changée",
        "unknown_setting" to "Réglage inconnu",
        // Playlists enregistrées
        "playlist_name_needed" to "Donne un nom à la playlist",
        "queue_empty_nothing_to_save" to "La file est vide : rien à enregistrer",
        "playlist_updated" to "« %s » mise à jour (%d vidéos)",
        "playlist_saved" to "« %s » enregistrée (%d vidéos)",
        "playlist_deleted" to "Playlist supprimée",
        "playlist_not_found" to "Playlist introuvable",
        "playlist_empty_or_missing" to "Playlist vide ou introuvable",
        "from_playlist" to " depuis « %s »",
        // Ajout de vidéos
        "link_not_recognized" to "Lien YouTube non reconnu",
        "pair_tv_first" to "Associe d’abord ta TV dans YTubeLink",
        "importing_playlist" to "Import de la playlist…",
        "import_failed" to "Import impossible : %s",
        "playing_on_tv" to "Lecture sur la TV",
        "plays_next" to "Passera juste après",
        "added_in_turn" to "Ajouté : passera à son tour (%de à venir)",
        "added_at_end" to "Ajouté à la fin de la file",
        "video_added" to "%d vidéo ajoutée",
        "videos_added" to "%d vidéos ajoutées",
        "and_playing_on_tv" to ", lecture sur la TV",
        "queue_cleared" to "File vidée",
        "remove_own_only" to "Tu ne peux retirer que les vidéos que tu as ajoutées",
        // YouTube
        "suggestions_unavailable" to "Suggestions YouTube indisponibles",
        "search_failed" to "La recherche YouTube a échoué",
        "type_something" to "Tape quelque chose à chercher",
        "youtube_video" to "Vidéo YouTube",
        // TV
        "pair_code_invalid" to "Code TV invalide : il doit contenir 12 chiffres",
        "pair_code_unknown" to "Code inconnu ou expiré : affiche un nouveau code sur la TV",
        "pair_failed" to "Échec de l’association",
        "youtube_unexpected_answer" to "Réponse inattendue de YouTube",
        "youtube_incomplete_answer" to "Réponse incomplète de YouTube",
        "tv_paired" to "%s associée",
        "tv_removed" to "TV retirée",
        "tv_renamed" to "TV renommée",
        "tv_name_needed" to "Donne un nom à la TV",
        "tv_not_found" to "TV introuvable",
        "tv_address_unknown" to "Adresse de TV inconnue",
        "tv_no_answer" to "La TV n’a pas répondu",
        "youtube_launching" to "YouTube se lance sur la TV…",
        "no_tv" to "Aucune TV associée",
        "connecting_to" to "Connexion à %s…",
        "youtube_closed_on" to "%s : app YouTube fermée ?",
        "nothing_playing" to "Rien en lecture",
        "unknown_key" to "Touche inconnue",
        "autoplay_unsupported" to "Cette TV ne permet pas de régler la lecture auto",
        "autoplay_on" to "Lecture auto de la TV activée",
        "autoplay_off" to "Lecture auto de la TV coupée",
        "no_ad" to "Pas de pub en cours",
        "remote_ios" to "app YouTube (iPhone, iPad)",
        "remote_android" to "app YouTube (Android)",
        "remote_browser" to "navigateur",
        // Mode soirée
        "party_already_on" to "Le mode soirée est déjà actif",
        "party_needs_wifi" to "Connecte d’abord le téléphone au Wi-Fi (ou active son partage de connexion)",
        "party_start_failed" to "Impossible d’ouvrir le mode soirée : %s",
        "party_on" to "Mode soirée activé",
        "party_off" to "Mode soirée désactivé",
        "party_wifi_lost" to "Le téléphone n’est plus connecté au Wi-Fi",
        "party_closed" to "Le mode soirée est terminé ou a été relancé : rescanne le QR code.",
        "owner_only" to "Réservé au propriétaire de l’app",
        "not_allowed" to "L’hôte ne l’a pas permis",
        "guest_not_found" to "Cet invité n’est plus là",
        "guest_now_admin" to "%s est maintenant admin",
        "guest_not_admin" to "%s n’est plus admin",
        "vote_counted" to "Vote compté : %d sur %d pour passer",
        "vote_already" to "Tu as déjà voté (%d sur %d)",
        "vote_skipped" to "Majorité atteinte : titre suivant",
        "not_in_queue" to "Ce titre n’est plus dans la file",
        "like_upcoming_only" to "Seuls les titres à venir peuvent être aimés",
        "like_own" to "Tu ne peux pas aimer ton propre titre",
        "like_already" to "Tu as déjà aimé ce titre",
        "like_moved" to "Aimé : le titre remonte",
        "like_counted" to "Aimé",
        "invite_to_party" to "Inviter à la soirée",
        // Erreurs
        "bad_request" to "Requête invalide",
        "error" to "Erreur : %s",
        "unknown_route" to "Route inconnue : %s",
        "unknown_action" to "Action inconnue",
        "request_too_big" to "Requête trop grosse",
        // Android (fenêtres, notification)
        "ok" to "OK",
        "yes" to "Oui",
        "cancel" to "Annuler",
        "notif_channel" to "Lecture sur la TV",
        "previous" to "Précédent",
        "play" to "Lecture",
        "pause" to "Pause",
        "next" to "Suivant",
        "quit" to "Quitter",
    )
}
