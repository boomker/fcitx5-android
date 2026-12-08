/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomShuangpinSchemeCodecTest {
    @Test
    fun defaultSchemeUsesXiaoheMappings() {
        val scheme = CustomShuangpinSchemeCodec.defaultScheme()
        assertEquals(CustomShuangpinSchemeCodec.DEFAULT_NAME, scheme.name)
        assertEquals("*", scheme.zeroInitial)
        assertEquals("v", scheme.initials["zh"])
        assertEquals("i", scheme.initials["ch"])
        assertEquals("u", scheme.initials["sh"])
        assertEquals("d", scheme.finals["ai"])
        assertEquals("s", scheme.finals["ong"])
        assertEquals("v", scheme.finals["v"])
    }

    @Test
    fun defaultSchemeDisplayNameUsesLocalizedFallbackWithoutChangingStoredName() {
        val scheme = CustomShuangpinSchemeCodec.defaultScheme()

        assertEquals(
            "Custom Shuangpin",
            localizedCustomShuangpinName(scheme.name, "Custom Shuangpin")
        )
        assertEquals(CustomShuangpinSchemeCodec.DEFAULT_NAME, scheme.name)
        assertEquals(
            "My Shuangpin",
            localizedCustomShuangpinName("My Shuangpin", "Custom Shuangpin")
        )
    }

    @Test
    fun generatedSpDatContainsNameAndMappings() {
        val scheme = CustomShuangpinScheme(name = "我的双拼", zeroInitial = "o*")
            .copy(
                initials = mapOf("zh" to "v", "ch" to "i", "sh" to "u"),
                finals = mapOf("ai" to "l", "an" to "j", "ong" to "s")
            )
        val text = CustomShuangpinSchemeCodec.toSpDat(scheme)

        assertTrue(text.contains("方案名称=我的双拼"))
        assertTrue(text.contains("=o*"))
        assertTrue(text.contains("zh=v"))
        assertTrue(text.contains("ch=i"))
        assertTrue(text.contains("sh=u"))
        assertTrue(text.contains("ai=l"))
        assertTrue(text.contains("an=j"))
        assertTrue(text.contains("ong=s"))
    }

    @Test
    fun parsedSpDatRoundTripsKnownMappings() {
        val text = """
            [方案]
            方案名称=测试方案

            [零声母标识]
            =O*

            [声母]
            zh=v
            ch=i
            sh=u

            [韵母]
            ai=l
            an=j
            ing=;
        """.trimIndent()

        val scheme = CustomShuangpinSchemeCodec.parseSpDat(text)

        assertEquals("测试方案", scheme.name)
        assertEquals("o*", scheme.zeroInitial)
        assertEquals("v", scheme.initials["zh"])
        assertEquals("i", scheme.initials["ch"])
        assertEquals("u", scheme.initials["sh"])
        assertEquals("l", scheme.finals["ai"])
        assertEquals("j", scheme.finals["an"])
        assertEquals(";", scheme.finals["ing"])
    }

    @Test
    fun builtInNamesAreRejected() {
        assertFalse(CustomShuangpinSchemeCodec.isValidName("自然码"))
        assertFalse(CustomShuangpinSchemeCodec.isValidName("小鹤"))
        assertFalse(CustomShuangpinSchemeCodec.isValidName("  "))
        assertTrue(CustomShuangpinSchemeCodec.isValidName("我的双拼"))
    }

    @Test
    fun zeroInitialValidationAcceptsLettersAndStar() {
        assertTrue(CustomShuangpinSchemeCodec.isValidZeroInitial("o*"))
        assertTrue(CustomShuangpinSchemeCodec.isValidZeroInitial("a"))
        assertFalse(CustomShuangpinSchemeCodec.isValidZeroInitial(""))
        assertFalse(CustomShuangpinSchemeCodec.isValidZeroInitial("O*"))
        assertFalse(CustomShuangpinSchemeCodec.isValidZeroInitial("o?"))
    }

    @Test
    fun syllableOverridesAreParsedAndGenerated() {
        val text = """
            [方案]
            方案名称=测试方案

            [声母]
            zh=v

            [韵母]
            ai=d

            [音节]
            ju=jv
            shi=ui
            shi=is
            e=ee
        """.trimIndent()

        val scheme = CustomShuangpinSchemeCodec.parseSpDat(text)
        assertEquals(listOf("ui", "is"), scheme.syllables["shi"])
        assertEquals(listOf("jv"), scheme.syllables["ju"])
        assertEquals(listOf("ee"), scheme.syllables["e"])

        val generated = CustomShuangpinSchemeCodec.toSpDat(scheme)
        assertTrue(generated.contains("[音节]"))
        assertTrue(generated.contains("ju=jv"))
        assertTrue(generated.contains("shi=ui"))
        assertTrue(generated.contains("shi=is"))
        assertTrue(generated.contains("e=ee"))
    }

    @Test
    fun schemeFileImportsIniWithMetadataAndZeroInitialFinals() {
        val text = "\uFEFF" + """
            [metadata]
            title=首道双拼

            [声母]
            zh=V
            ch=I
            sh=E

            [韵母]
            iu=Q
            uan=T
            van=T
            v=V
            ve=B
            vn=Z

            [零声母韵母]
            a=AA
            ai=AI
            ang=AJ
            e=UE
            eng=UF
        """.trimIndent()

        val result = CustomShuangpinSchemeCodec.parseSchemeFile(
            text,
            CustomShuangpinScheme(id = "shoudao")
        )

        assertNotNull(result)
        result!!
        assertEquals("首道双拼", result.scheme.name)
        assertEquals("shoudao", result.scheme.id)
        assertEquals("v", result.scheme.initials["zh"])
        assertEquals("i", result.scheme.initials["ch"])
        assertEquals("e", result.scheme.initials["sh"])
        assertEquals("q", result.scheme.finals["iu"])
        assertEquals("t", result.scheme.finals["uan"])
        assertEquals("v", result.scheme.finals["v"])
        assertEquals("b", result.scheme.finals["ve"])
        assertEquals(listOf("aa"), result.scheme.syllables["a"])
        assertEquals(listOf("ai"), result.scheme.syllables["ai"])
        assertEquals(listOf("aj"), result.scheme.syllables["ang"])
        assertEquals(listOf("ue"), result.scheme.syllables["e"])
        assertEquals(listOf("uf"), result.scheme.syllables["eng"])
        assertTrue(result.skippedLines.any { it.contains("van=T") })
        assertTrue(result.skippedLines.any { it.contains("vn=Z") })
    }

    @Test
    fun schemeFileParsesZeroInitialMarkerAndCommaSeparatedKeys() {
        val text = """
            [零声母标识]
            =O*

            [音节]
            shi=ui,is
        """.trimIndent()

        val result = CustomShuangpinSchemeCodec.parseSchemeFile(text, CustomShuangpinScheme())

        assertNotNull(result)
        assertEquals("o*", result!!.scheme.zeroInitial)
        assertEquals(listOf("ui", "is"), result.scheme.syllables["shi"])
    }

    @Test
    fun schemeFileKeepsCategoriesMissingFromTheFile() {
        val base = CustomShuangpinScheme(
            name = "Base",
            id = "mine",
            zeroInitial = "a",
            initials = mapOf("zh" to "v"),
            finals = mapOf("ai" to "d"),
            syllables = mapOf("ju" to listOf("jv"))
        )

        val result = CustomShuangpinSchemeCodec.parseSchemeFile("[音节]\nshi=ui,is", base)

        assertNotNull(result)
        result!!
        assertEquals("Base", result.scheme.name)
        assertEquals("mine", result.scheme.id)
        assertEquals("a", result.scheme.zeroInitial)
        assertEquals(base.initials, result.scheme.initials)
        assertEquals(base.finals, result.scheme.finals)
        assertEquals(listOf("ui", "is"), result.scheme.syllables["shi"])
        assertFalse(result.scheme.syllables.containsKey("ju"))
    }

    @Test
    fun schemeFileReportsConflictingInitialAndFinalMappings() {
        val text = """
            [声母]
            zh=v
              zh=I
            [韵母]
            ai=d
            ai=l
        """.trimIndent()

        val result = CustomShuangpinSchemeCodec.parseSchemeFile(text, CustomShuangpinScheme())

        assertNotNull(result)
        result!!
        assertEquals(mapOf("zh" to "v"), result.scheme.initials)
        assertEquals(mapOf("ai" to "d"), result.scheme.finals)
        assertEquals(listOf("  zh=I", "ai=l"), result.skippedLines)
        assertEquals(1, result.initialCount)
        assertEquals(1, result.finalCount)
        val generated = CustomShuangpinSchemeCodec.toSpDat(result.scheme)
        assertTrue(generated.contains("zh=v"))
        assertTrue(generated.contains("ai=d"))
        assertFalse(generated.contains("zh=i"))
        assertFalse(generated.contains("ai=l"))
    }

    @Test
    fun schemeFileAcceptsRepeatedIdenticalMappings() {
        val text = """
            zh=v
            ZH=V
            ai=d
            AI=D
        """.trimIndent()

        val result = CustomShuangpinSchemeCodec.parseSchemeFile(text, CustomShuangpinScheme())

        assertNotNull(result)
        result!!
        assertEquals(mapOf("zh" to "v"), result.scheme.initials)
        assertEquals(mapOf("ai" to "d"), result.scheme.finals)
        assertTrue(result.skippedLines.isEmpty())
        assertEquals(1, result.initialCount)
        assertEquals(1, result.finalCount)
    }

    @Test
    fun schemeFileClearsExplicitlyEmptyCategories() {
        val base = CustomShuangpinSchemeCodec.defaultScheme().copy(
            syllables = mapOf("ju" to listOf("jv"))
        )

        val emptySections = listOf(
            "[声母]\n[韵母]\n[音节]",
            "[Initials]\n[Finals]\n[Syllables]",
            "[声母]\n# no initials\n[韵母]\n; no finals\n[音节]\n\n# no syllables"
        )
        for (sections in emptySections) {
            val result = CustomShuangpinSchemeCodec.parseSchemeFile(sections, base)

            assertNotNull(result)
            result!!
            assertTrue(result.scheme.initials.isEmpty())
            assertTrue(result.scheme.finals.isEmpty())
            assertTrue(result.scheme.syllables.isEmpty())
            assertEquals(base.name, result.scheme.name)
            assertEquals(base.id, result.scheme.id)
            assertEquals(base.zeroInitial, result.scheme.zeroInitial)
            assertEquals(0, result.initialCount)
            assertEquals(0, result.finalCount)
            assertEquals(0, result.syllableCount)
            assertTrue(result.skippedLines.isEmpty())
        }
    }

    @Test
    fun schemeFileClearsOnlyTheExplicitlyEmptyCategory() {
        val base = CustomShuangpinSchemeCodec.defaultScheme().copy(
            syllables = mapOf("ju" to listOf("jv"))
        )

        val result = CustomShuangpinSchemeCodec.parseSchemeFile("[零声母韵母]", base)

        assertNotNull(result)
        result!!
        assertEquals(base.initials, result.scheme.initials)
        assertEquals(base.finals, result.scheme.finals)
        assertTrue(result.scheme.syllables.isEmpty())
    }

    @Test
    fun schemeFileRoundTripsGeneratedEmptyMappings() {
        val source = CustomShuangpinScheme(name = "Empty mappings")
        val base = CustomShuangpinSchemeCodec.defaultScheme().copy(
            syllables = mapOf("ju" to listOf("jv"))
        )
        val text = CustomShuangpinSchemeCodec.toSpDat(source)

        val result = CustomShuangpinSchemeCodec.parseSchemeFile(
            text,
            base
        )

        assertNotNull(result)
        assertEquals(source, result!!.scheme)
    }

    @Test
    fun schemeFileKeepsInvalidInitialsWhileImportingValidFinals() {
        val base = CustomShuangpinSchemeCodec.defaultScheme()
        for (invalidLine in listOf("zh=123", "=123")) {
            val result = CustomShuangpinSchemeCodec.parseSchemeFile(
                "[声母]\n$invalidLine\n[韵母]\nai=l",
                base
            )

            assertNotNull(result)
            result!!
            assertEquals(base.initials, result.scheme.initials)
            assertEquals(mapOf("ai" to "l"), result.scheme.finals)
            assertEquals(listOf(invalidLine), result.skippedLines)
            assertEquals(0, result.initialCount)
            assertEquals(1, result.finalCount)
        }
    }

    @Test
    fun schemeFileKeepsInvalidFinalsWhileImportingValidInitials() {
        val base = CustomShuangpinSchemeCodec.defaultScheme()
        for (invalidLine in listOf("ai=?", "=123")) {
            val result = CustomShuangpinSchemeCodec.parseSchemeFile(
                "[Finals]\n$invalidLine\n[Initials]\nzh=i",
                base
            )

            assertNotNull(result)
            result!!
            assertEquals(mapOf("zh" to "i"), result.scheme.initials)
            assertEquals(base.finals, result.scheme.finals)
            assertEquals(listOf(invalidLine), result.skippedLines)
            assertEquals(1, result.initialCount)
            assertEquals(0, result.finalCount)
        }
    }

    @Test
    fun schemeFileKeepsInvalidSyllablesWhileImportingValidFinals() {
        val base = CustomShuangpinSchemeCodec.defaultScheme().copy(
            syllables = mapOf("ju" to listOf("jv"))
        )
        for (invalidLine in listOf("shi=123", "=123")) {
            val result = CustomShuangpinSchemeCodec.parseSchemeFile(
                "[音节]\n$invalidLine\n[韵母]\nai=l",
                base
            )

            assertNotNull(result)
            result!!
            assertEquals(base.syllables, result.scheme.syllables)
            assertEquals(mapOf("ai" to "l"), result.scheme.finals)
            assertEquals(listOf(invalidLine), result.skippedLines)
            assertEquals(0, result.syllableCount)
            assertEquals(1, result.finalCount)
        }
    }

    @Test
    fun schemeFileReturnsNullWhenMappingSectionsContainOnlyInvalidLines() {
        assertNull(
            CustomShuangpinSchemeCodec.parseSchemeFile(
                "[声母]\nzh=123\n[韵母]\nai=?",
                CustomShuangpinSchemeCodec.defaultScheme()
            )
        )
    }

    @Test
    fun schemeFileReturnsNullWithoutMappings() {
        assertNull(
            CustomShuangpinSchemeCodec.parseSchemeFile(
                "[metadata]\ntitle=只有名字",
                CustomShuangpinScheme()
            )
        )
    }
}
