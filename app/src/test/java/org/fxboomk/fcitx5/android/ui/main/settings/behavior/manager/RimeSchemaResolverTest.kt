/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings.behavior.manager

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RimeSchemaResolverTest {

    @Test
    fun `readLabels prefers deployed list and resolves compiled schema names`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            val build = File(root, "build").apply { mkdirs() }
            File(root, "default.custom.yaml").writeText(
                """
                schema_list:
                  - schema: custom
                """.trimIndent()
            )
            File(build, "default.yaml").writeText(
                """
                schema_list:
                  - schema: luna_pinyin
                  - schema: flypy
                  - schema: luna_pinyin
                other_list:
                  - schema: ignored
                """.trimIndent()
            )
            File(build, "luna_pinyin.schema.yaml").writeText("name: 朙月拼音\n")
            File(build, "flypy.schema.yaml").writeText("name: \"小鹤双拼\" # display name\n")

            assertEquals(listOf("朙月拼音", "小鹤双拼"), RimeSchemaResolver.readLabels(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `readLabels falls back to custom and source defaults when deployment is absent`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            File(root, "default.custom.yaml").writeText(
                """
                schema_list:
                  - schema: custom
                  - schema: quoted # inline comment
                """.trimIndent()
            )
            assertEquals(listOf("custom", "quoted"), RimeSchemaResolver.readLabels(root))

            File(root, "default.custom.yaml").writeText(
                "patch:\n  schema_list:\n    - {schema: custom}\n"
            )
            assertEquals(listOf("custom"), RimeSchemaResolver.readLabels(root))

            File(root, "default.custom.yaml").delete()
            File(root, "default.yaml").writeText("schema_list:\n  - schema: source\n")
            assertEquals(listOf("source"), RimeSchemaResolver.readLabels(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `parseSchemaIds only reads the schema_list block`() {
        val yaml =
            """
            patch:
              schema_list:
                - schema: first
                - schema: 'second'
              unrelated:
                - schema: ignored
            """.trimIndent()

        assertEquals(listOf("first", "second"), RimeSchemaResolver.parseSchemaIds(yaml))
        assertTrue(RimeSchemaResolver.parseSchemaIds("name: no-list").isEmpty())
    }

    @Test
    fun `readEnabledIds does not expose deployed defaults without user selection`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            File(root, "build").mkdirs()
            File(root, "build/default.yaml").writeText("schema_list:\n  - schema: bundled\n")
            assertTrue(RimeSchemaResolver.readEnabledIds(root).isEmpty())
            File(root, "default.custom.yaml").writeText("patch:\n  menu/page_size: 9\n")
            assertTrue(RimeSchemaResolver.readEnabledIds(root).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `readEnabledIds only returns explicit user schemas`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            File(root, "build").mkdirs()
            File(root, "build/default.yaml").writeText("schema_list:\n  - schema: bundled\n  - schema: custom\n")
            File(root, "default.yaml").writeText("schema_list:\n  - schema: source\n")
            File(root, "default.custom.yaml").writeText(
                "patch:\n  schema_list:\n    - {schema: custom}\n    - schema: 'other' # enabled\n"
            )
            assertEquals(listOf("custom", "other"), RimeSchemaResolver.readEnabledIds(root))
            File(root, "default.custom.yaml").writeText("patch/schema_list:\n  - schema: custom\n")
            assertEquals(listOf("custom"), RimeSchemaResolver.readEnabledIds(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `readEnabledIds respects explicit empty selections without falling back`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            File(root, "build").mkdirs()
            File(root, "build/default.yaml").writeText("schema_list:\n  - schema: bundled\n")
            File(root, "default.yaml").writeText("schema_list:\n  - schema: source\n")
            for (yaml in listOf("patch:\n  schema_list: []\n", "schema_list:\n", "patch/schema_list: [ ] # none\n")) {
                File(root, "default.custom.yaml").writeText(yaml)
                assertTrue(RimeSchemaResolver.readEnabledIds(root).isEmpty())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `readEnabledIds accepts source selection when custom file has no schema list`() {
        val root = Files.createTempDirectory("rime-schema-test").toFile()
        try {
            File(root, "default.yaml").writeText("schema_list:\n  - schema: source\n")
            assertEquals(listOf("source"), RimeSchemaResolver.readEnabledIds(root))
            File(root, "default.custom.yaml").writeText("patch:\n  menu/page_size: 9\n")
            assertEquals(listOf("source"), RimeSchemaResolver.readEnabledIds(root))
            File(root, "default.yaml").writeText("schema_list: []\n")
            assertTrue(RimeSchemaResolver.readEnabledIds(root).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `readSelectedIds prefers user customization and supports patch key`() {
        val root = Files.createTempDirectory("rime-selected-test").toFile()
        try {
            val build = File(root, "build").apply { mkdirs() }
            File(build, "default.yaml").writeText("schema_list:\n  - schema: deployed\n")
            File(root, "default.yaml").writeText("schema_list:\n  - schema: source\n")
            File(root, "default.custom.yaml").writeText(
                "patch/schema_list:\n  - schema: first\n  - schema: second\n"
            )

            assertEquals(listOf("first", "second"), RimeSchemaResolver.readSelectedIds(root))

            File(root, "default.custom.yaml").writeText(
                "patch:\n  schema_list:\n    - {schema: luna_pinyin_simp}\n"
            )
            assertEquals(listOf("luna_pinyin_simp"), RimeSchemaResolver.readSelectedIds(root))

            File(root, "default.custom.yaml").delete()
            assertEquals(listOf("source"), RimeSchemaResolver.readSelectedIds(root))

            File(root, "default.yaml").delete()
            assertEquals(listOf("deployed"), RimeSchemaResolver.readSelectedIds(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `parseSelectorItems returns only checked schema IDs`() {
        val items = listOf(
            "1\tluna_pinyin_simp\t朙月拼音・简化字",
            "0\tluna_pinyin\t朙月拼音",
            "1\tstroke\t五笔画",
            "invalid row",
            "1\tluna_pinyin_simp\tDuplicate"
        ).joinToString("\n")

        assertEquals(
            listOf("luna_pinyin_simp", "stroke"),
            RimeSchemaResolver.parseSelectorItems(items)
        )
    }
}
