package clauderc.app.machines

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import java.time.Instant
import androidx.test.ext.junit.runners.AndroidJUnit4
import clauderc.app.protocol.Machine
import clauderc.app.protocol.ProtocolJson
import clauderc.app.testing.machine
import clauderc.app.ui.theme.ClaudercTheme
import clauderc.app.ui.theme.MachineOs
import clauderc.app.ui.theme.OsIcons
import clauderc.app.ui.theme.palette
import clauderc.app.ui.theme.resolveMachineOs
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OsIconTest {
    @get:Rule val compose = createComposeRule()

    @Test fun resolvesKeysAliasesAndMissingSystems() {
        assertEquals(16, MachineOs.entries.size)
        for (os in MachineOs.entries) {
            assertEquals(os, resolveMachineOs(os.key))
            assertEquals(os, resolveMachineOs(" \t${os.name.uppercase()}\n"))
        }
        val aliases = mapOf(
            "Mac OS" to MachineOs.MacOS,
            " Darwin " to MachineOs.MacOS,
            "Arch Linux" to MachineOs.Arch,
            "archarm" to MachineOs.Arch,
            "openSUSE-Tumbleweed" to MachineOs.OpenSUSE,
            "sles" to MachineOs.OpenSUSE,
            "Manjaro-ARM" to MachineOs.Manjaro,
            "Linux\tMint" to MachineOs.Mint,
        )
        for ((raw, expected) in aliases) assertEquals(raw, expected, resolveMachineOs(raw))
        for (raw in listOf(null, "", " \n", "freebsd", "opensusefoo", "manjarofoo")) {
            assertEquals(raw, MachineOs.Unknown, resolveMachineOs(raw))
        }
    }

    @Test fun eachFillIsAnIndependentEvenOddPath() {
        for (os in MachineOs.entries) {
            val icon = OsIcons.forOs(os)
            assertSame(icon, OsIcons.forOs(os))
            assertEquals(os.key, icon.name)
            assertEquals(os.key, if (os == MachineOs.NixOS) 6 else 1, icon.root.size)
            for (path in icon.root) {
                assertTrue(os.key, path is VectorPath && path.pathData.isNotEmpty() && path.pathFillType == PathFillType.EvenOdd)
            }
        }
    }

    @Test fun machineRoundTripPreservesAnAbsentOrReportedOs() {
        val cases = listOf(
            """{"id":"m","name":"dev","lastSeenAt":"2026-11-12T09:30:00Z"}""" to null,
            """{"id":"m","name":"dev","lastSeenAt":"2026-11-12T09:30:00Z","os":"wsl"}""" to "wsl",
        )
        for ((input, os) in cases) {
            val decoded = ProtocolJson.decodeFromString<Machine>(input)
            assertEquals(os, decoded.os)
            val encoded = ProtocolJson.encodeToJsonElement(Machine.serializer(), decoded).jsonObject
            assertEquals(os?.let { JsonPrimitive(it) }, encoded["os"])
            assertEquals(decoded, ProtocolJson.decodeFromJsonElement(Machine.serializer(), encoded))
        }
    }

    @Test fun lightHubAlignsAndTintsMachineIcons() = checkHub(dark = false)
    @Test fun darkHubAlignsAndTintsMachineIcons() = checkHub(dark = true)

    @Test
    @Config(sdk = [35], qualifiers = "w320dp-h800dp-xhdpi")
    fun narrowScreenOfflineRowStacksStatusSoMachineNameStaysReadable() {
        val oldSeen = Instant.parse("2026-11-01T07:30:00Z")
        val machines = listOf(
            machine("m-a", "华硕开发主机", online = false, lastSeen = oldSeen, os = "wsl"),
            machine("m-b", "ROG Zephyrus M16 开发机", online = false, lastSeen = oldSeen, os = "debian"),
            machine("m-c", "ops", online = true, os = "macos"),
        )
        compose.setContent {
            ClaudercTheme(darkTheme = true) {
                InkHubSheet(emptyList(), machines, "m-c", {}, {}, {}, {})
            }
        }
        val d = compose.density.density
        val addLeft = compose.onNodeWithText("添加目标机", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        val shortNameBounds = compose.onNodeWithText("华硕开发主机", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val longNameBounds = compose.onNodeWithText("ROG Zephyrus M16 开发机", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val opsBounds = compose.onNodeWithText("ops", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val onlineBounds = compose.onNodeWithText("在线", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val rowABounds = compose.onNodeWithTag("machineRow:m-a").fetchSemanticsNode().boundsInRoot
        val statusABounds = compose.onAllNodesWithText("离线 · ", substring = true, useUnmergedTree = true)[0]
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        // On a 320dp screen, long offline rows stack status under the name so the name keeps full readable width.
        assertEquals(addLeft, shortNameBounds.left, 1f)
        assertEquals(addLeft, statusABounds.left, 1f)
        assertTrue("expected offline status below name, got name=$shortNameBounds status=$statusABounds", statusABounds.top >= shortNameBounds.bottom)
        assertTrue("expected full 6-CJK-char width >= 90dp, got ${shortNameBounds.width / d}dp", shortNameBounds.width >= 90 * d)
        assertTrue("expected long name to use full width >= 150dp, got ${longNameBounds.width / d}dp", longNameBounds.width >= 150 * d)
        assertTrue("row should stay tall enough for two lines", rowABounds.height >= 52 * d)
        // Meanwhile an online row stays cleanly on one line.
        assertEquals(opsBounds.center.y, onlineBounds.center.y, 4 * d)
    }

    private fun checkHub(dark: Boolean) {
        val cases = listOf(
            machine("m1", "工作室", os = "darwin") to MachineOs.MacOS,
            machine("m2", "开发机", os = "wsl") to MachineOs.Wsl,
            machine("m3", "服务器", online = false, os = "debian") to MachineOs.Debian,
            machine("m4", "旧机器") to MachineOs.Unknown,
        )
        val c = palette(dark)
        compose.setContent {
            ClaudercTheme(darkTheme = dark) {
                // Compare the entire slot to the expected 24dp glyph on the plain panel color.
                Row {
                    for ((m, os) in cases) {
                        Box(Modifier.size(34.dp).background(c.float).testTag("expected:${m.id}"), contentAlignment = Alignment.Center) {
                            Icon(OsIcons.forOs(os), null, Modifier.size(24.dp), tint = if (m.online) c.fg else c.fg2)
                        }
                    }
                }
                InkHubSheet(emptyList(), cases.map { it.first }, "m1", {}, {}, {}, {})
            }
        }

        val d = compose.density.density
        fun labelLeft(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        val add = compose.onNodeWithText("添加目标机")
        val left = add.fetchSemanticsNode().boundsInRoot.left
        val textLeft = labelLeft("添加目标机")
        assertEquals(left + 66 * d, textLeft, 1f)
        val pixels = add.captureToImage().toPixelMap()
        val dash = (0 until (textLeft - left).toInt()).filter { x -> (0 until pixels.height).any { y -> pixels[x, y] == c.faint } }
        val circleCenter = left + (dash.first() + dash.last() + 1) / 2f
        assertEquals(left + 35 * d, circleCenter, 1f)

        for ((m, _) in cases) {
            val slot = compose.onNodeWithTag("machineOs:${m.id}", useUnmergedTree = true).assertIsDisplayed()
            val bounds = slot.fetchSemanticsNode().boundsInRoot
            val row = compose.onNodeWithTag("machineRow:${m.id}").fetchSemanticsNode().boundsInRoot
            assertEquals(34 * d, bounds.width, 1f)
            assertEquals(34 * d, bounds.height, 1f)
            assertEquals(circleCenter, bounds.center.x, 1f)
            assertEquals(row.center.y, bounds.center.y, 1f)
            assertEquals(textLeft, labelLeft(m.name), 1f)
            val expected = compose.onNodeWithTag("expected:${m.id}").captureToImage().toPixelMap()
            val actual = slot.captureToImage().toPixelMap()
            val tint = if (m.online) c.fg else c.fg2
            // The dialog composites antialiased edges separately from the reference window.
            for (y in 0 until expected.height) for (x in 0 until expected.width) {
                val color = expected[x, y]
                if (color == c.float || color == tint) assertEquals(m.name, color, actual[x, y])
            }
        }
    }
}
