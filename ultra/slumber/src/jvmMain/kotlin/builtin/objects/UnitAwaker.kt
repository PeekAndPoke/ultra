package io.peekandpoke.ultra.slumber.builtin.objects

import io.peekandpoke.ultra.slumber.Awaker

/**
 * Awaker for [Unit]. A null reads as [Unit] (Slumber writes `Unit` as null), and so does a map (kotlinx writes `{}`);
 * anything else awakes to null, which the engine refuses (C6). A nullable `Unit?` reads a null as null.
 */
internal class UnitAwaker(private val nullable: Boolean) : Awaker {

    override fun awake(data: Any?, context: Awaker.Context): Any? = when (data) {
        null -> if (nullable) null else Unit
        is Map<*, *> -> Unit
        else -> null
    }
}
