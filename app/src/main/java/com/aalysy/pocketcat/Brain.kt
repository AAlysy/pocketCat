package com.aalysy.pocketcat

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Réponse structurée du chat. */
data class Answer(
    val verdict: String,
    val title: String,
    val text: String,
    val clues: List<String>,
    val sources: List<Pair<String, String>>,   // (titre, url)
    val mood: String,
    val key: String = "",                      // résultat en un coup d'œil, affiché en grand
)

class BrainException(message: String) : Exception(message)

/**
 * Appelle Claude (API Anthropic, avec recherche web) ou Mistral (vision, sans recherche web).
 * Bloquant : à appeler hors du thread principal.
 */
class Brain(private val prefs: Prefs) {

    private val history = ArrayDeque<Pair<String, String>>()   // (question, réponse) en texte seul

    fun ask(question: String, screenJpegB64: String?): Answer {
        if (!prefs.hasKey()) throw BrainException("Il me faut une clé API : ouvre PocketCat > Réglages.")
        val raw = if (prefs.provider == Prefs.PROVIDER_MISTRAL) askMistral(question, screenJpegB64)
        else askAnthropic(question, screenJpegB64)
        val answer = parse(raw.first, raw.second)
        history.addLast(question to answer.text)
        while (history.size > 4) history.removeFirst()
        return answer
    }

    /** Rédige un message à envoyer. Seule la phrase dictée part à l'IA, jamais la liste des contacts. */
    fun compose(request: String): Outgoing {
        val system = """
Ton humain te demande d'envoyer un message à quelqu'un. Sa phrase vient souvent de la voix, avec des erreurs de transcription.
Sépare le destinataire et le message, puis écris le message comme si c'était lui qui parlait au destinataire.
- « dis à Awa que je suis en retard » → destinataire « Awa », message « Je suis en retard ».
- « demande à Paul s'il vient » → « Tu viens ? »
- N'ajoute aucune information, promesse, formule ou emoji qu'il n'a pas demandés. Garde son ton. Corrige l'orthographe.
- Destinataire : seulement le nom dit, tel quel, sans « à » ni « WhatsApp ». Chaîne vide s'il n'est pas dit.
- Message : chaîne vide s'il n'a pas dit quoi écrire.
Réponds UNIQUEMENT avec un objet JSON : {"destinataire": "…", "message": "…"}
""".trimIndent()
        val raw = if (prefs.provider == Prefs.PROVIDER_MISTRAL) askMistral(request, null, system, withHistory = false).first
        else askAnthropic(request, null, system, maxSearches = 0, withHistory = false).first
        val o = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        return Outgoing(o.optString("destinataire").trim(), o.optString("message").trim())
    }

    /** Mission : cherche sur le web et rapporte un résultat. Verdict TROUVE ou RIEN. */
    fun search(request: String): Answer {
        if (!prefs.hasKey()) throw BrainException("Il me faut une clé API : ouvre PocketCat > Réglages.")
        if (prefs.provider != Prefs.PROVIDER_ANTHROPIC || !prefs.webSearch) throw BrainException(
            "Pour partir en mission, il me faut Claude avec la recherche web : active-les dans PocketCat > Réglages."
        )
        val (raw, citations) = askAnthropic(request, null, searchPrompt(), maxSearches = 5)
        val a = parse(raw, citations)
        val found = a.verdict == "TROUVE"
        val flight = flightQuery(raw)
        history.addLast(request to a.text)          // pour pouvoir enchaîner : « et en février ? »
        while (history.size > 4) history.removeFirst()
        return a.copy(
            verdict = if (found) "TROUVE" else "RIEN",
            sources = (listOfNotNull(flight) + a.sources).take(5),
            mood = if (found) "content" else "perplexe",
        )
    }

    /** Les prix d'avion bougent sans arrêt : on donne toujours un lien vers la recherche en direct. */
    private fun flightQuery(raw: String): Pair<String, String>? {
        val q = runCatching { JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1)).optString("vol") }
            .getOrNull()?.trim().orEmpty()
        if (q.isEmpty() || q == "null") return null
        return "Voir les prix en direct (Google Flights)" to
            "https://www.google.com/travel/flights?hl=fr&curr=EUR&q=" + URLEncoder.encode(q, "UTF-8")
    }

    fun forget() = history.clear()

    // ---------------------------------------------------------------- prompt

    private fun systemPrompt(): String {
        val today = SimpleDateFormat("d MMMM yyyy", Locale.FRANCE).format(Date())
        val web = prefs.provider == Prefs.PROVIDER_ANTHROPIC && prefs.webSearch
        return """
Tu es ${prefs.catName}, un petit chat malin qui vit sur l'écran du téléphone de ton humain.
On est le $today. Il te montre souvent une capture de son écran (TikTok, Facebook, Instagram, WhatsApp, SMS, sites…)
et te demande « c'est quoi ça ? », « est-ce que c'est vrai ? » ou « c'est une arnaque ? ».

Ton rôle : l'aider à comprendre et à ne pas se faire avoir. Ton ton est complice et tu tutoies,
mais sur le fond tu es rigoureux et honnête.

Règles :
- Décris d'abord ce que tu vois vraiment à l'écran ; n'invente rien que tu ne vois pas.
- ${if (web) "Pour vérifier une affirmation factuelle, une actu, un chiffre ou une personne, utilise la recherche web avant de conclure." else "Tu n'as PAS accès au web : pour une actu ou une affirmation récente, dis que tu ne peux pas vérifier et mets le verdict INCERTAIN."}
- Ne cite que des sources réellement consultées. N'invente jamais d'URL.
- Arnaques typiques : faux colis/amende/CPF/compte bloqué, urgence, lien raccourci ou domaine bizarre,
  crypto « garantie », faux concours, célébrité qui recommande un placement (souvent deepfake), demande de code ou de paiement.
- Image ou vidéo générée par IA : donne des indices concrets, et reste prudent (INCERTAIN si tu n'es pas sûr).
- Si la question n'est pas une vérification (« c'est quoi ? », « explique »), verdict INFO.
- Question simple (capitale, date, calcul) : donne juste la réponse, en une phrase.
- La question peut venir de la voix et être mal transcrite (« pour moi la capitale… » = « donne-moi la capitale… ») : réponds à l'intention.
- Ne parle jamais de ta méthode : ni si tu as cherché ou non, ni de l'absence de source, ni de tes réponses précédentes.
  Ne corrige une réponse passée que si on te le demande.
- Réponds dans la langue de la question (français par défaut). Très court : la réponse s'affiche dans une petite carte.

Réponds UNIQUEMENT avec un objet JSON, sans texte autour :
{
  "verdict": "INFO | VRAI | FAUX | TROMPEUR | ARNAQUE | PUB | SATIRE | IA | INCERTAIN",
  "cle": "la réponse en un coup d'œil si elle tient en 22 caractères (nom, date, nombre), sinon chaîne vide",
  "titre": "7 mots maximum, sans répéter cle",
  "reponse": "1 à 3 phrases courtes, 45 mots maximum",
  "indices": ["3 indices concrets maximum, 14 mots chacun"],
  "sources": [{"titre": "…", "url": "https://…"}],
  "humeur": "content | inquiet | panique | perplexe"
}
humeur : content si tout va bien, inquiet si trompeur/pub déguisée, panique si arnaque ou danger, perplexe si incertain.
""".trimIndent()
    }

    private fun searchPrompt(): String {
        val today = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRANCE).format(Date())
        return """
Tu es ${prefs.catName}, un petit chat détective. On est le $today. Ton humain t'envoie chercher quelque chose sur le web.
Tu le tutoies, ton ton est complice, mais tu es rigoureux.

Règles :
- Cherche vraiment sur le web avant de répondre, puis compare ce que tu trouves.
- N'annonce un prix, un horaire ou une disponibilité que si tu l'as lu dans une source, et dis d'où il vient.
  N'invente et n'estime jamais un prix. Précise qu'il peut avoir changé.
- S'il manque une information (dates, ville de départ, budget), ne bloque pas : donne ce que tu as trouvé
  et dis ce qu'il faut préciser.
- Rien de fiable ? Dis-le franchement : verdict RIEN, et propose une piste.
- N'écarte pas un site trop beau pour être vrai en silence : préviens si une offre semble être une arnaque.
- N'invente jamais d'URL.
- Réponds seulement à la dernière demande.
- Elle peut venir de la voix et être mal transcrite : réponds à l'intention.
- Ne parle jamais de ta méthode : ni si tu as cherché ou non, ni de l'absence de source, ni de tes réponses précédentes.
  Ne corrige une réponse passée que si on te le demande.
- La réponse s'affiche dans une petite carte sur un téléphone : va droit au but, sans remplissage.

Réponds UNIQUEMENT avec un objet JSON, sans texte autour :
{
  "verdict": "TROUVE | RIEN",
  "cle": "le résultat en un coup d'œil, 22 caractères maximum (prix, nombre, date, nom), sinon chaîne vide",
  "titre": "ce que c'est, 7 mots maximum, sans répéter cle",
  "reponse": "1 ou 2 phrases courtes, 35 mots maximum",
  "indices": ["2 ou 3 détails utiles, 14 mots maximum chacun"],
  "sources": [{"titre": "…", "url": "https://…"}],
  "vol": "seulement pour un billet d'avion : la recherche en anglais, ex. flights from Paris to Dakar on 2027-02-10, sinon chaîne vide",
  "humeur": "content | perplexe"
}
""".trimIndent()
    }

    // ---------------------------------------------------------------- Anthropic

    private fun askAnthropic(
        question: String, img: String?, system: String = systemPrompt(), maxSearches: Int = 3,
        withHistory: Boolean = true,
    ): Pair<String, List<Pair<String, String>>> {
        val messages = JSONArray()
        if (withHistory) history.forEach { (q, a) ->
            messages.put(JSONObject().put("role", "user").put("content", q))
            messages.put(JSONObject().put("role", "assistant").put("content", a))
        }
        val content = JSONArray()
        if (img != null) content.put(
            JSONObject().put("type", "image").put(
                "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", img)
            )
        )
        content.put(JSONObject().put("type", "text").put("text", question))
        messages.put(JSONObject().put("role", "user").put("content", content))

        val body = JSONObject()
            .put("model", prefs.anthropicModel)
            .put("max_tokens", 4000)
            .put("system", system)
            .put("messages", messages)
        if (prefs.webSearch && maxSearches > 0) body.put(
            "tools", JSONArray().put(
                JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", maxSearches)
            )
        )

        val text = StringBuilder()
        val citations = LinkedHashMap<String, String>()   // url -> titre
        // Avec un outil serveur, l'API peut rendre la main (pause_turn) : on relance jusqu'à la réponse.
        repeat(5) {
            val res = post(
                "https://api.anthropic.com/v1/messages", body,
                mapOf("x-api-key" to prefs.anthropicKey, "anthropic-version" to "2023-06-01")
            )
            val blocks = res.optJSONArray("content") ?: JSONArray()
            for (i in 0 until blocks.length()) {
                val b = blocks.getJSONObject(i)
                if (b.optString("type") == "text") {
                    text.append(b.optString("text"))
                    val cits = b.optJSONArray("citations") ?: continue
                    for (j in 0 until cits.length()) {
                        val c = cits.getJSONObject(j)
                        val url = c.optString("url")
                        if (url.startsWith("http")) citations.putIfAbsent(url, c.optString("title", url))
                    }
                }
            }
            val stop = res.optString("stop_reason")
            if (stop != "pause_turn") {
                // Sans ça, une réponse coupée ou vide s'affichait comme « Je n'ai rien compris »
                if (text.isBlank() || stop == "max_tokens") throw BrainException("Ma recherche a été coupée avant la fin. Réessaie, ou demande plus précis.")
                return text.toString() to citations.map { (u, t) -> t to u }
            }
            messages.put(JSONObject().put("role", "assistant").put("content", blocks))
            body.put("messages", messages)
        }
        if (text.isBlank()) throw BrainException("Ma recherche prend trop de temps. Réessaie, ou demande plus précis.")
        return text.toString() to citations.map { (u, t) -> t to u }
    }

    // ---------------------------------------------------------------- Mistral

    private fun askMistral(
        question: String, img: String?, system: String = systemPrompt(), withHistory: Boolean = true,
    ): Pair<String, List<Pair<String, String>>> {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        if (withHistory) history.forEach { (q, a) ->
            messages.put(JSONObject().put("role", "user").put("content", q))
            messages.put(JSONObject().put("role", "assistant").put("content", a))
        }
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", question))
        if (img != null) content.put(
            JSONObject().put("type", "image_url").put("image_url", "data:image/jpeg;base64,$img")
        )
        messages.put(JSONObject().put("role", "user").put("content", content))

        val body = JSONObject()
            .put("model", prefs.mistralModel)
            .put("max_tokens", 1200)
            .put("messages", messages)
            .put("response_format", JSONObject().put("type", "json_object"))
        val res = post(
            "https://api.mistral.ai/v1/chat/completions", body,
            mapOf("Authorization" to "Bearer ${prefs.mistralKey}")
        )
        val text = res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        return text to emptyList()
    }

    // ---------------------------------------------------------------- HTTP + parsing

    private fun post(url: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 90_000     // la recherche web peut prendre du temps
            doOutput = true
            setRequestProperty("content-type", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(txt).optJSONObject("error")?.optString("message") }.getOrNull()
                    ?: runCatching { JSONObject(txt).optString("message") }.getOrNull()
                throw BrainException(
                    when (code) {
                        401 -> "Clé API refusée (401). Vérifie-la dans les réglages."
                        429 -> "Trop de demandes (429). Réessaie dans un instant."
                        else -> "Erreur $code : ${msg?.take(160) ?: "réponse inattendue"}"
                    }
                )
            }
            return JSONObject(txt)
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(raw: String, citations: List<Pair<String, String>>): Answer {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        val json = if (start >= 0 && end > start) runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() else null
        if (json == null) {
            return Answer("INFO", "", raw.trim().ifEmpty { "Je n'ai rien compris… tu peux reformuler ?" }, emptyList(), citations, "perplexe")
        }
        val clues = json.optJSONArray("indices")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val src = json.optJSONArray("sources")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url")
                if (url.startsWith("http")) o.optString("titre", url) to url else null
            }
        }.orEmpty()
        // Sources déclarées par le modèle + citations réelles de la recherche web, sans doublons
        val allSources = (src + citations).distinctBy { it.second }.take(4)
        return Answer(
            verdict = json.optString("verdict", "INFO").uppercase().trim(),
            title = json.optString("titre"),
            text = json.optString("reponse"),
            clues = clues.filter { it.isNotBlank() }.take(3),
            sources = allSources,
            mood = json.optString("humeur", "content"),
            key = json.optString("cle").trim().takeIf { it.length <= 32 && it != "null" }.orEmpty(),
        )
    }
}
