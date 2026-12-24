package com.mai.wol.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceCommandTest {

    @Test
    fun commandsSurviveStorage() {
        val commands = listOf(
            DeviceCommand("Uyku", "powershell -Command \"a; b(0,0,0)\""),
            DeviceCommand("Yeniden Başlat", "systemctl reboot")
        )
        assertEquals(commands, DeviceCommand.decode(DeviceCommand.encode(commands)))
        assertEquals(emptyList<DeviceCommand>(), DeviceCommand.decode(""))
    }

    @Test
    fun unfinishedEntriesAreDroppedAndSeparatorsCannotSplitAnEntry() {
        val stored = DeviceCommand.encode(
            listOf(DeviceCommand("", "reboot"), DeviceCommand("Boş", "  "), DeviceCommand("A\tB", "echo 1\nreboot"))
        )
        assertEquals(listOf(DeviceCommand("A B", "echo 1 reboot")), DeviceCommand.decode(stored))
        assertEquals(emptyList<DeviceCommand>(), DeviceCommand.decode("no tab here"))
    }
}
