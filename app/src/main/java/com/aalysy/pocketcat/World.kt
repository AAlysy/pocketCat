package com.aalysy.pocketcat

/**
 * Le lien entre le fond d'écran vivant et le chat (même processus, thread principal).
 * Quand l'écran d'accueil est visible, c'est le dragon qui joue la scène ; ailleurs, c'est le chat.
 */
object World {
    private var scene: DragonScene? = null

    /** Le dragon est à l'écran, là, maintenant. */
    val visible get() = scene != null

    /** Posés par CatService tant qu'il tourne. onTap rend false s'il lui manque le micro. */
    var onTap: (() -> Boolean)? = null
    var onDoubleTap: (() -> Unit)? = null

    /** Dragon allumé, éteint ou retiré : la notification du chat se met à jour. */
    var onPower: (() -> Unit)? = null

    val headX get() = scene?.headX ?: 0f
    val headY get() = scene?.headY ?: 0f

    fun show(s: DragonScene) { scene = s; replay(s) }
    fun hide(s: DragonScene) { if (scene === s) scene = null }

    /** Une bulle ou une carte est ouverte : il ne se promène pas. */
    var hold = false
        set(v) { field = v; scene?.hold = v }

    // La mission continue même si on quitte l'écran d'accueil : on retient où elle en est.
    private var pending: ((DragonScene) -> Unit)? = null

    /** Une demande est en cours : écoute, réflexion ou mission. */
    val busy get() = pending != null

    private fun replay(s: DragonScene) { s.hold = hold; pending?.invoke(s) ?: s.idle() }

    private fun stay(a: (DragonScene) -> Unit) { pending = a; scene?.let(a) }

    fun listen() = stay { it.play(DragonScene.Act.LISTEN) }
    fun think() = stay { it.play(DragonScene.Act.THINK) }
    fun missionArrive() = stay { it.play(DragonScene.Act.SALUTE) }
    fun missionLeave() { scene?.play(DragonScene.Act.LEAVE); pending = { it.play(DragonScene.Act.AWAY) } }
    fun missionAway() = stay { it.play(DragonScene.Act.AWAY) }
    fun missionBack(ok: Boolean) = stay { it.back(ok) }
    fun idle() { pending = null; scene?.idle() }

    /** Réaction ponctuelle à une réponse : contente, inquiète, bredouille, ou flamme anti-arnaque. */
    fun react(mood: String) {
        pending = null
        scene?.play(
            when (mood) {
                "panique" -> DragonScene.Act.FLAME
                "inquiet" -> DragonScene.Act.WORRIED
                "perplexe" -> DragonScene.Act.SAD
                else -> DragonScene.Act.HAPPY
            }
        )
    }

    fun face(name: String): Sprites.Frame? = scene?.let { Sprites.Frame(it.art.get(name), null) }
}
