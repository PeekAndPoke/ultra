package io.peekandpoke.ultra.slumber

import org.atteo.classindex.ClassIndex
import org.atteo.classindex.IndexSubclasses
import kotlin.reflect.KClass

/**
 * Intended as the implementation of [Polymorphic.Parent.childTypes] for a COMPANION object: it resolves
 * the class declaring that companion and returns the `KClass.indexedSubClasses` of it.
 *
 * Deprecated (ULTRA-00340 decision 16): the index is built per compilation unit, so a module that never ran the
 * classindex processor contributes no children. A failure is no longer swallowed: a receiver that is not a
 * companion object throws an [IllegalStateException], and an error of the index propagates.
 */
@Deprecated("Make the hierarchy sealed, or list its children in childTypes explicitly.")
fun Polymorphic.Parent.indexedSubClasses(): Set<KClass<*>> {
    val declaring = this::class.java.declaringClass
        ?: error(
            "indexedSubClasses() needs a companion object of the parent class, but ${this::class.qualifiedName} " +
                    "is not one"
        )

    return declaring.kotlin.indexedSubClasses
}

/**
 * A set of sub-classes indexed by [ClassIndex], looked up through the class loader of the parent class.
 *
 * To make this work, the parent class needs to be annotated with [IndexSubclasses], AND every module
 * that declares sub-classes must run the classindex annotation processor — the index is built per
 * compilation unit, so an un-processed module contributes nothing and fails silently. Read once per resolution;
 * a `childTypes` getter that calls it re-reads the index each time, `by lazy` avoids that.
 */
internal val <T : Any> KClass<T>.indexedSubClasses
    get(): Set<KClass<out T>> = ClassIndex.getSubclasses(java, java.classLoader).map { it.kotlin }.toSet()
