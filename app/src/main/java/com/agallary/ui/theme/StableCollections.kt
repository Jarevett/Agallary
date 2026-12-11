package com.agallary.ui.theme

import androidx.compose.runtime.Immutable

/**
 * Lightweight zero-dependency `@Immutable` collection wrappers so Compose compiler
 * marks hot composables taking list/set parameters as 100% skippable without adding
 * `kotlinx-collections-immutable` to the APK.
 */
@Immutable
class ImmutableList<out T>(private val delegate: List<T>) : List<T> by delegate {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ImmutableList<*> && delegate == other.delegate)

    override fun hashCode(): Int = delegate.hashCode()
    override fun toString(): String = delegate.toString()
}

@Immutable
class ImmutableSet<out T>(private val delegate: Set<T>) : Set<T> by delegate {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ImmutableSet<*> && delegate == other.delegate)

    override fun hashCode(): Int = delegate.hashCode()
    override fun toString(): String = delegate.toString()
}

fun <T> immutableListOf(vararg elements: T): ImmutableList<T> =
    ImmutableList(elements.asList())

fun <T> List<T>.toImmutableList(): ImmutableList<T> =
    if (this is ImmutableList<T>) this else ImmutableList(this)

fun <T> Set<T>.toImmutableSet(): ImmutableSet<T> =
    if (this is ImmutableSet<T>) this else ImmutableSet(this)
