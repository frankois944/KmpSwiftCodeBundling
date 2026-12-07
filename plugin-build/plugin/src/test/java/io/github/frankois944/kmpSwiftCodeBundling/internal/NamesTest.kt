package io.github.frankois944.kmpSwiftCodeBundling.internal

import org.junit.Assert.assertEquals
import org.junit.Test

class NamesTest {
    @Test
    fun `lowerCamelCaseName joins the parts`() {
        assertEquals("processSwiftSourcesIosArm64", lowerCamelCaseName("processSwiftSources", "iosArm64"))
    }

    @Test
    fun `lowerCamelCaseName skips null and empty parts`() {
        assertEquals("processSwiftSourcesIosArm64", lowerCamelCaseName("processSwiftSources", null, "", "iosArm64"))
    }

    @Test
    fun `lowerCamelCaseName lowercases only the first part`() {
        assertEquals("processSwiftSourcesIosArm64", lowerCamelCaseName("ProcessSwiftSources", "IosArm64"))
    }
}
