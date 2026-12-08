package io.github.frankois944.example

/**
 * Kotlin for the iOS platforms of this module - and what makes the Swift beside it visible at all.
 *
 * The compiler is handed source *files*, so a directory holding nothing but `.swift` is one the
 * plugin never hears about. One Kotlin file in the directory is enough.
 */
public fun platformName(): String = "iOS"
