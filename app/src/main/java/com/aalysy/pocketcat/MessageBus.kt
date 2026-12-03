package com.aalysy.pocketcat

/** Message reçu, transmis au chat (même process, pas besoin d'IPC). */
data class IncomingMessage(
    val app: String,
    val sender: String,
    val text: String,
    val reasons: List<String>,
    val score: Int,
)

object CatBus {
    @Volatile var onMessage: ((IncomingMessage) -> Unit)? = null
}

/**
 * Analyse anti-arnaque LOCALE : gratuite, instantanée, rien ne quitte le téléphone.
 * Le LLM ne sert qu'à confirmer, sur demande de l'utilisateur.
 *
 * Score : 0 rien repéré · 1 prudence · 2-3 suspect · 4+ arnaque probable.
 * Les raisons sont des bouts de phrase (« parle d'un colis ») pour pouvoir écrire « Ce message parle d'un colis ».
 */
object ScamCheck {

    data class Analysis(val score: Int, val reasons: List<String>, val links: List<LinkAnalyzer.Report>) {
        val level: Level get() = when {
            score >= 4 -> Level.DANGER
            score >= 2 -> Level.SUSPECT
            score >= 1 -> Level.PRUDENCE
            else -> Level.RAS
        }
    }

    enum class Level { RAS, PRUDENCE, SUSPECT, DANGER }

    private class Rule(val regex: Regex, val reason: String, val points: Int)

    private fun r(p: String, reason: String, points: Int = 1) = Rule(Regex(p, RegexOption.IGNORE_CASE), reason, points)

    private val rules = listOf(
        r("colis|livraison|frais de (port|livraison|douane)|r[ée]exp[ée]di|point relais", "parle d'un colis ou d'une livraison"),
        r("amende|antai|contravention|avis de paiement|majoration", "parle d'une amende", 2),
        r("imp[oô]ts|ameli|carte vitale|\\bcaf\\b|\\bcpf\\b|mon ?compte ?formation|urssaf|france ?travail|crit'?air", "imite une administration"),
        r("compte (a [ée]t[ée] |est |sera )?(bloqu|suspendu|restreint|d[ée]sactiv)|activit[ée] (inhabituelle|suspecte)|op[ée]ration (suspecte|inhabituelle)", "menace de bloquer un compte", 2),
        r("urgent|imm[ée]diatement|dernier (rappel|avis)|sous 24 ?h|sous 48 ?h|avant minuit|aujourd'hui seulement|d[ée]lai expir", "met la pression pour agir vite"),
        // les vrais SMS de code (« ne le partagez pas ») sont légitimes : on ne signale que la DEMANDE de le donner
        r("(envoie|envoyez|transf[èée]re|transf[ée]rez|communique|communiquez|donne|donnez|renvoie|renvoyez)-(moi|nous) (le|ce|ton|votre|les) codes?|(me|nous) (lire|donner|envoyer|transmettre|communiquer|dicter|confirmer) (le|ce|ton|votre|les) codes?|\\b(lis|lisez|dicte|dictez)(-moi|-nous)? (le|ce|ton|votre|les) codes?", "demande de transmettre un code reçu par SMS", 3),
        r("conseiller (bancaire|de (votre|ta) banque)|service (des )?fraudes?|opposition sur (votre|ta) carte", "se fait passer pour la banque", 2),
        r("crypto|bitcoin|investis|rendement garanti|placement (s[ûu]r|garanti)|gagn[ée] (jusqu'[àa] )?\\d+ ?(€|euros)", "promet de l'argent facile", 2),
        r("(maman|papa|\\bmam\\b|\\bpap\\b).{0,60}(nouveau num[ée]ro|t[ée]l[ée]phone (cass[ée]|tomb[ée]))", "ressemble à l'arnaque « nouveau numéro »", 3),
        r("vous avez gagn[ée]|f[ée]licitations.{0,40}(gagn|s[ée]lectionn)|tirage au sort|lot [àa] r[ée]cup[ée]rer", "annonce un faux gain", 2),
        r("remboursement|trop[- ]per[cç]u|rembourser", "promet un remboursement"),
        r("mise [àa] jour (de )?(vos|tes) (informations|coordonn[ée]es)|confirm(er|ez) (vos|tes) (informations|coordonn[ée]es)", "demande de « mettre à jour » des informations", 2),
        r("\\b(089\\d|0899)[ .]?\\d", "demande d'appeler un numéro surtaxé", 2),
        r("carte cadeau|transcash|pcs|neosurf|western union", "demande un paiement intraçable", 3),
    )

    fun analyze(text: String): Analysis {
        val reasons = mutableListOf<String>()
        var score = 0
        rules.forEach { rule -> if (rule.regex.containsMatchIn(text)) { reasons += rule.reason; score += rule.points } }
        val links = LinkAnalyzer.analyze(text)
        links.forEach { rep -> score += rep.score; reasons += rep.reasons }
        // un message alarmant + un lien = schéma classique de phishing
        if (links.isNotEmpty() && score >= 2) score += 1
        return Analysis(score, reasons.distinct(), links)
    }
}

/**
 * Analyse des liens sans jamais les ouvrir : ouvrir un lien d'arnaque, même en arrière-plan,
 * peut confirmer à l'escroc que le numéro est actif.
 */
object LinkAnalyzer {

    data class Report(val url: String, val host: String, val score: Int, val reasons: List<String>)

    private val URL = Regex(
        "(?i)\\b((?:https?://|www\\.)[^\\s<>\"']+|[a-z0-9][a-z0-9-]{0,62}(?:\\.[a-z0-9-]{1,63})*\\.(?:fr|com|net|org|info|io|co|me|xyz|top|click|link|live|online|site|shop|store|icu|cfd|sbs|vip|buzz|app|ly|gd|cc|ru|cn|tk|ml|ga|cf|gq|pw|work|support|help|services)(?:/[^\\s<>\"']*)?)"
    )

    private val SHORTENERS = setOf(
        "bit.ly", "tinyurl.com", "t.co", "cutt.ly", "is.gd", "rebrand.ly", "ow.ly", "shorturl.at", "rb.gy",
        "t.ly", "s.id", "tiny.cc", "lnkd.in", "buff.ly", "goo.su", "urlz.fr", "shorturl.fr", "v.gd", "qrco.de",
    )

    private val BAD_TLDS = setOf(
        "xyz", "top", "click", "link", "live", "online", "site", "shop", "icu", "cfd", "sbs", "vip", "buzz",
        "tk", "ml", "ga", "cf", "gq", "pw", "work", "support", "help", "rest", "monster", "cyou", "bond",
    )

    /** mot-clé dans le nom de domaine -> (nom affiché, domaines officiels) */
    private val BRANDS: Map<String, Pair<String, List<String>>> = mapOf(
        "ameli" to ("l'Assurance Maladie" to listOf("ameli.fr")),
        "impots" to ("les impôts" to listOf("impots.gouv.fr")),
        "antai" to ("l'ANTAI (amendes)" to listOf("antai.gouv.fr")),
        "amende" to ("l'ANTAI (amendes)" to listOf("antai.gouv.fr", "amendes.gouv.fr")),
        "moncompteformation" to ("Mon Compte Formation" to listOf("moncompteformation.gouv.fr")),
        "cpf" to ("Mon Compte Formation" to listOf("moncompteformation.gouv.fr")),
        "caf" to ("la CAF" to listOf("caf.fr")),
        "urssaf" to ("l'Urssaf" to listOf("urssaf.fr")),
        "critair" to ("Crit'Air" to listOf("certificat-air.gouv.fr")),
        "laposte" to ("La Poste" to listOf("laposte.fr", "laposte.net", "labanquepostale.fr")),
        "colissimo" to ("Colissimo" to listOf("colissimo.fr", "laposte.fr")),
        "chronopost" to ("Chronopost" to listOf("chronopost.fr")),
        "mondialrelay" to ("Mondial Relay" to listOf("mondialrelay.fr", "mondialrelay.com")),
        "dhl" to ("DHL" to listOf("dhl.com", "dhl.fr", "dhl.de")),
        "fedex" to ("FedEx" to listOf("fedex.com")),
        "vinted" to ("Vinted" to listOf("vinted.fr", "vinted.com")),
        "leboncoin" to ("Leboncoin" to listOf("leboncoin.fr")),
        "netflix" to ("Netflix" to listOf("netflix.com")),
        "paypal" to ("PayPal" to listOf("paypal.com", "paypal.fr", "paypal.me")),
        "amazon" to ("Amazon" to listOf("amazon.fr", "amazon.com", "amzn.to", "amzn.eu")),
        "apple" to ("Apple" to listOf("apple.com", "icloud.com")),
        "icloud" to ("Apple" to listOf("icloud.com", "apple.com")),
        "microsoft" to ("Microsoft" to listOf("microsoft.com", "live.com", "outlook.com", "office.com")),
        "whatsapp" to ("WhatsApp" to listOf("whatsapp.com", "wa.me")),
        "boursorama" to ("BoursoBank" to listOf("boursorama.com", "boursobank.com")),
        "boursobank" to ("BoursoBank" to listOf("boursobank.com", "boursorama.com")),
        "creditagricole" to ("le Crédit Agricole" to listOf("credit-agricole.fr", "credit-agricole.com")),
        "societegenerale" to ("la Société Générale" to listOf("societegenerale.fr", "societegenerale.com", "sg.fr")),
        "bnpparibas" to ("BNP Paribas" to listOf("bnpparibas", "bnpparibas.fr", "bnpparibas.com")),
        "labanquepostale" to ("La Banque Postale" to listOf("labanquepostale.fr")),
        "caisse-epargne" to ("la Caisse d'Épargne" to listOf("caisse-epargne.fr")),
        "caisseepargne" to ("la Caisse d'Épargne" to listOf("caisse-epargne.fr")),
        "creditmutuel" to ("le Crédit Mutuel" to listOf("creditmutuel.fr")),
        "orange" to ("Orange" to listOf("orange.fr", "orange.com", "sosh.fr")),
        "bouygues" to ("Bouygues Telecom" to listOf("bouyguestelecom.fr")),
        "edf" to ("EDF" to listOf("edf.fr")),
        "franceconnect" to ("FranceConnect" to listOf("franceconnect.gouv.fr")),
    )

    private val SOFT_WORDS = listOf(
        "suivi", "colis", "livraison", "rembours", "verif", "secure", "securite", "login", "connexion", "compte",
        "update", "maj", "paiement", "payer", "frais", "douane", "impaye", "dossier", "activation", "debloc",
    )

    fun extractUrls(text: String): List<String> =
        URL.findAll(text)
            .filter { m -> m.range.first == 0 || text[m.range.first - 1] != '@' }   // pas les adresses e-mail
            .map { it.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '»') }.distinct().take(5).toList()

    fun analyze(text: String): List<Report> = extractUrls(text).map { analyzeUrl(it) }

    fun analyzeUrl(raw: String): Report {
        val withScheme = if (raw.startsWith("http", ignoreCase = true)) raw else "https://$raw"
        val host = runCatching { java.net.URI(withScheme).host }.getOrNull()?.lowercase()?.removePrefix("www.")
            ?: raw.lowercase().substringAfter("://").substringBefore('/').removePrefix("www.")
        val reasons = mutableListOf<String>()
        var score = 0
        val flat = host.replace("-", "").replace(".", "")
        val tld = host.substringAfterLast('.')

        fun isOfficial(domains: List<String>) = domains.any { host == it || host.endsWith(".$it") }

        when {
            host in SHORTENERS -> { score += 2; reasons += "contient un lien raccourci ($host) qui cache la vraie adresse" }
            Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host) -> { score += 3; reasons += "contient un lien vers une adresse IP au lieu d'un site" }
        }
        if (host.contains("xn--")) { score += 3; reasons += "contient un lien avec des lettres déguisées ($host)" }

        // un nom de marque ou d'administration dans un domaine qui n'est pas le sien
        // mots courts (caf, cpf, edf, dhl, apple…) : il faut un mot entier, sinon « cafe.fr » imiterait la CAF
        val tokens = host.split('.', '-')
        val brand = BRANDS.entries.firstOrNull { (kw, _) ->
            val k = kw.replace("-", "")
            if (k.length <= 5) tokens.any { it == k } else flat.contains(k)
        }
        if (brand != null && !isOfficial(brand.value.second)) {
            score += 3
            reasons += "contient un lien qui imite ${brand.value.first} ($host n'est pas ${brand.value.second.first()})"
        }
        if (host.contains("gouv") && !host.endsWith(".gouv.fr") && !host.endsWith("gouvernement.fr")) {
            score += 3; reasons += "contient un faux lien « gouv » ($host ne finit pas par .gouv.fr)"
        }
        if (tld in BAD_TLDS) { score += 2; reasons += "contient un lien en .$tld, une extension très utilisée par les arnaques" }
        if (raw.startsWith("http://", ignoreCase = true)) { score += 1; reasons += "contient un lien non sécurisé (http)" }

        val soft = SOFT_WORDS.count { flat.contains(it) }
        if (soft > 0 && brand == null) { score += minOf(soft, 2); reasons += "contient un lien au nom alarmant ($host)" }
        if (host.count { it == '-' } >= 3 || host.count { it == '.' } >= 4) { score += 1; reasons += "contient un lien à l'adresse anormalement longue" }

        return Report(raw, host, score, reasons)
    }
}
