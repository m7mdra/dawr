package dawr.core

import dawr.core.DeviceKind.ANDROID_EMU
import dawr.core.DeviceKind.ANDROID_REAL
import dawr.core.DeviceKind.DESKTOP
import dawr.core.DeviceKind.IOS_SIM
import dawr.core.DeviceState.OFFLINE
import dawr.core.DeviceState.ONLINE
import dawr.core.DeviceState.SHUTDOWN
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OtherDevicesTest {
    private val udid = "AAAAAAAA-0000-4000-8000-000000000001"
    private val mine = Device("android:avd:Pixel_7", ANDROID_EMU, "emulator-5554", "Pixel_7", "Android 14", ONLINE)
    private val known = listOf(
        mine,
        Device("android:PHONE0001", ANDROID_REAL, "PHONE0001", "SM-G991B", "Android 14", ONLINE),
        Device("android:avd:test", ANDROID_EMU, "test", "test", null, SHUTDOWN),
        Device("android:avd:Old", ANDROID_EMU, "emulator-5554", "Old", null, OFFLINE),
        Device("ios:$udid", IOS_SIM, udid, "iPhone 17", "iOS 27", ONLINE),
        Device("manual:mac", DESKTOP, "mac", "mac", null, ONLINE),
    )

    private fun check(vararg command: String) = otherDeviceIn(command.toList(), mine, known)

    @Test
    fun `an argument that names another device is refused`() {
        assertEquals("PHONE0001 is android:PHONE0001, which this lease does not cover.", check("flutter", "test", "-d", "PHONE0001"))
        listOf(
            arrayOf("adb", "-s", "PHONE0001", "install", "app.apk"),
            arrayOf("sh", "-c", "cd app && adb -s PHONE0001 install app.apk"),
            arrayOf("tool", "--device=PHONE0001"),
            arrayOf("tool", "android:PHONE0001"),
            arrayOf("xcodebuild", "test", "-destination", "id=${udid.lowercase()}"),
            arrayOf("env", "ANDROID_SERIAL=PHONE0001", "./gradlew", "connectedCheck"),
            arrayOf("flutter", "test", "-dPHONE0001"),
            arrayOf("sh", "-c", "scrcpy -sPHONE0001"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `adb may not pick a device without naming it, or name an unknown one`() {
        listOf(
            arrayOf("adb", "-d", "install", "app.apk"),
            arrayOf("/opt/sdk/adb", "-e", "shell"),
            arrayOf("adb", "-t", "3", "shell"),
            arrayOf("adb", "-t3", "shell"),
            arrayOf("adb", "-P", "5037", "-d", "shell"),
            arrayOf("bash", "-c", "true; 'adb' -d install app.apk"),
            arrayOf("adb", "-s", "UNKNOWN", "shell"),
            arrayOf("adb", "-s0123", "shell"),
            arrayOf("adb", "--one-device", "UNKNOWN", "start-server"),
            arrayOf("sh", "-c", "adb \\\n  -d install app.apk"),
        ).forEach { assertNotNull(check(*it), it.joinToString(" ")) }
    }

    @Test
    fun `a phone on Wi-Fi can also be named by its hardware serial`() {
        val phone = Device("android:PHONE0002", ANDROID_REAL, "192.168.1.5:5555", "SM-G991B", "Android 14", ONLINE)

        listOf("192.168.1.5:5555", "PHONE0002").forEach { assertNull(otherDeviceIn(listOf("adb", "-s", it, "shell"), phone, known + phone)) }
        assertNotNull(otherDeviceIn(listOf("adb", "-s", "PHONE0001", "shell"), phone, known + phone))
    }

    @Test
    fun `everything else passes`() {
        listOf(
            arrayOf("adb", "install", "-d", "-t", "app.apk"),
            arrayOf("adb", "-s", "emulator-5554", "shell", "ls", "-d", "/sdcard"),
            arrayOf("sh", "-c", "adb -s \"\$ANDROID_SERIAL\" shell"),
            arrayOf("./gradlew", "test"),
            arrayOf("flutter", "build", "mac"),
            arrayOf("tool", "XPHONE0001", "PHONE0001-log.txt", "log-dPHONE0001"),
            arrayOf("find", ".", "-name", "adb", "-type", "f"),
        ).forEach { assertNull(check(*it), it.joinToString(" ")) }
    }
}
