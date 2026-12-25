package com.baris.tvappswitcher

import com.baris.tvappswitcher.dialogs.AdbSetupDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbSetupCommandTest {
    private fun runSnippetWithInitialServices(initialValue: String): String {
        val fullCommand = AdbSetupDialog.buildEnableServiceCommand()
        val prefix = "adb shell '"
        assertTrue("Expected adb shell single-quoted command", fullCommand.startsWith(prefix))
        assertTrue("Expected closing single quote", fullCommand.endsWith("'"))
        val shellBody = fullCommand.removePrefix(prefix).removeSuffix("'")

        val script =
            """
            STATE_FILE=$(mktemp)
            printf '%s' '$initialValue' > "${'$'}STATE_FILE"
            settings() {
                if [ "${'$'}1" = "get" ] && [ "${'$'}2" = "secure" ] && [ "${'$'}3" = "enabled_accessibility_services" ]; then
                    cat "${'$'}STATE_FILE"
                elif [ "${'$'}1" = "put" ] && [ "${'$'}2" = "secure" ] && [ "${'$'}3" = "enabled_accessibility_services" ]; then
                    printf '%s' "${'$'}4" > "${'$'}STATE_FILE"
                else
                    echo "UNEXPECTED_ARGS:${'$'}*" >&2
                    exit 99
                fi
            }
            $shellBody
            cat "${'$'}STATE_FILE"
            rm -f "${'$'}STATE_FILE"
            """.trimIndent()

        val process = ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        assertEquals("Shell snippet failed with output: $output", 0, exitCode)
        return output
    }

    @Test
    fun setsServiceWhenPreviouslyEmpty() {
        val result = runSnippetWithInitialServices("")
        assertEquals(AdbSetupDialog.SERVICE_COMPONENT, result)
    }

    @Test
    fun setsServiceWhenPreviouslyNullLiteral() {
        val result = runSnippetWithInitialServices("null")
        assertEquals(AdbSetupDialog.SERVICE_COMPONENT, result)
    }

    @Test
    fun appendsServicePreservingSingleExistingService() {
        val existing = "com.example.other/com.example.other.OtherService"
        val result = runSnippetWithInitialServices(existing)
        assertEquals("$existing:${AdbSetupDialog.SERVICE_COMPONENT}", result)
    }

    @Test
    fun appendsServicePreservingMultipleExistingServices() {
        val existing = "com.foo/.BarService:com.baz/com.baz.QuxService"
        val result = runSnippetWithInitialServices(existing)
        assertEquals("$existing:${AdbSetupDialog.SERVICE_COMPONENT}", result)
    }

    @Test
    fun doesNotDuplicateWhenFullComponentAlreadyPresent() {
        val existing = "com.foo/.BarService:${AdbSetupDialog.SERVICE_COMPONENT}:com.baz/.Qux"
        val result = runSnippetWithInitialServices(existing)
        assertEquals(existing, result)
    }

    @Test
    fun doesNotDuplicateWhenShortComponentAlreadyPresent() {
        val existing = "com.foo/.BarService:${AdbSetupDialog.SHORT_SERVICE_COMPONENT}"
        val result = runSnippetWithInitialServices(existing)
        assertEquals(existing, result)
    }
}
