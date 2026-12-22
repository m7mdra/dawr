package dawr.core.discovery

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import dawr.core.DeviceState.UNAUTHORIZED
import dawr.core.Discovery
import dawr.core.FoundDevice
import kotlin.io.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class AdbProviderTest {
    private val header = "List of devices attached\n"

    private fun properties(serial: String) =
        "adb -s $serial shell getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.serialno"

    private fun discover(vararg answers: Pair<String, String>, emulator: String? = "/sdk/emulator") =
        AdbProvider(Path("/sdk/adb"), emulator?.let(::Path), tools(*answers)).discover()

    @Test
    fun `finds phones, running emulators and stopped AVDs`() {
        val found = discover(
            "adb devices -l" to header +
                "emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1\n" +
                "PHONE0001              device usb:1-1 product:o1s model:SM_G991B device:o1s transport_id:2\n\n",
            "adb -s emulator-5554 emu avd name" to "Pixel_7\r\nOK\r\n",
            properties("emulator-5554") to "sdk_gphone64_arm64\n16\n36\nEMULATOR36X\n",
            properties("PHONE0001") to "SM-G991B\n14\n34\nPHONE0001\n",
            "emulator -list-avds" to "INFO    | Storing crashdata in: /tmp/x\nPixel_7\nTablet-API.34\n",
        )

        assertEquals(
            Discovery(
                listOf(
                    FoundDevice("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", 34, ONLINE),
                    FoundDevice("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 16", 36, ONLINE),
                    FoundDevice("android:avd:Tablet-API.34", ANDROID_EMU, "Tablet-API.34", "Tablet-API.34", null, null, SHUTDOWN),
                ),
            ),
            found,
        )
    }

    @Test
    fun `phones that cannot be used keep their state and are not asked for details`() {
        val found = discover(
            "adb devices -l" to "* daemon not running; starting now at tcp:5037\n* daemon started successfully\n" + header +
                "PHONE0001              unauthorized usb:1-1 transport_id:1\n" +
                "PHONE0002              no permissions (user in plugdev group; are your udev rules wrong?); see [http://x] usb:1-2 transport_id:2\n" +
                "PHONE0003              offline usb:1-3 transport_id:3\n" +
                "PHONE0004              recovery usb:1-4 product:o1s model:SM_G991B device:o1s transport_id:4\n",
            "emulator -list-avds" to "",
        )

        assertEquals(
            listOf(UNAUTHORIZED to null, UNAUTHORIZED to null, OFFLINE to null, OFFLINE to "SM G991B"),
            found.devices.map { it.state to it.name },
        )
    }

    @Test
    fun `one phone on USB and Wi-Fi is one device, by its hardware serial`() {
        val wifi = "adb-PHONE0001-aBcDeF (2)._adb-tls-connect._tcp"
        val found = discover(
            "adb devices -l" to header +
                "$wifi device product:o1s model:SM_G991B device:o1s transport_id:1\n" +
                "10.0.0.5:5555          device product:p model:P device:p transport_id:3\n" +
                "PHONE0001              device usb:1-1 product:o1s model:SM_G991B device:o1s transport_id:2\n",
            properties(wifi) to "SM-G991B\n14\n34\nPHONE0001\n",
            properties("PHONE0001") to "SM-G991B\n14\n34\nPHONE0001\n",
            properties("10.0.0.5:5555") to "P\n15\n35\nPHONE0002\n",
            "emulator -list-avds" to "",
        )

        assertEquals(
            setOf("android:PHONE0001" to "PHONE0001", "android:PHONE0002" to "10.0.0.5:5555"),
            found.devices.map { it.id to it.nativeId }.toSet(),
        )
    }

    @Test
    fun `a working Wi-Fi connection wins over an unauthorized cable`() {
        val found = discover(
            "adb devices -l" to header + "PHONE0001 unauthorized usb:1-1 transport_id:2\n10.0.0.5:5555 device model:P transport_id:3\n",
            properties("10.0.0.5:5555") to "P\n15\n35\nPHONE0001\n",
            "emulator -list-avds" to "",
        )

        assertEquals(listOf("10.0.0.5:5555" to ONLINE), found.devices.map { it.nativeId to it.state })
    }

    @Test
    fun `a Wi-Fi phone is left out until its serial is readable, with a warning only when it is online`() {
        val offline = discover("adb devices -l" to header + "10.0.0.5:5555 offline transport_id:3\n", "emulator -list-avds" to "")
        val online = discover("adb devices -l" to header + "10.0.0.5:5555 device transport_id:3\n", "emulator -list-avds" to "")

        assertEquals(Discovery(emptyList()), offline)
        assertEquals(Discovery(emptyList(), listOf("cannot identify the phone at 10.0.0.5:5555")), online)
    }

    @Test
    fun `an emulator without a readable name hides no other device and no AVD is called stopped`() {
        val found = discover(
            "adb devices -l" to header + "emulator-5554 offline transport_id:1\nPHONE0001 device usb:1-1 model:P transport_id:2\n",
            properties("PHONE0001") to "P\n14\n34\nPHONE0001\n",
            "emulator -list-avds" to "Pixel_7\n",
        )

        assertEquals(listOf("android:PHONE0001"), found.devices.map { it.id })
        assertEquals(listOf("cannot read the AVD name of emulator-5554"), found.warnings)
    }

    @Test
    fun `an online phone whose details fail is still online`() {
        val found = discover(
            "adb devices -l" to header + "PHONE0001 device usb:1-1 model:SM_G991B transport_id:2\n",
            "emulator -list-avds" to "",
        )

        assertEquals(listOf(FoundDevice("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM G991B", null, null, ONLINE)), found.devices)
    }

    @Test
    fun `a failing AVD list is a warning and phones still show`() {
        val found = discover("adb devices -l" to header + "PHONE0001 offline transport_id:2\n")

        assertEquals(1, found.devices.size)
        assertEquals(listOf("cannot list AVDs: unexpected command: emulator -list-avds"), found.warnings)
    }

    @Test
    fun `a missing emulator tool is not a warning`() {
        assertEquals(Discovery(emptyList()), discover("adb devices -l" to header, emulator = null))
    }

    @Test
    fun `a failing adb fails the source, and no adb means no source`() {
        assertFailsWith<ToolFailedException> { discover() }
        assertFalse(AdbProvider(null, Path("/sdk/emulator"), tools()).isAvailable())
    }
}
