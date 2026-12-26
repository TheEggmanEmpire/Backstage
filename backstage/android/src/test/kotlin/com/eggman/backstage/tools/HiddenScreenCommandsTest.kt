package com.eggman.backstage.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenScreenCommandsTest {
    @Test fun appControlIsSentToTheScreenTools() {
        for (command in listOf("am start -n com.app/.Main --display 8", "cmd activity start -n a/.b", "monkey -p com.app 1",
            "input -d 8 keyevent KEYCODE_WAKEUP", "am task resize 3 0 0 10 10",
            "dumpsys display; input tap 5 5", "/system/bin/input tap 5 5", "true && am start -n a/.b")) assertNotNull(command, HiddenScreenCommands.redirect(command))
        for (command in listOf("pm list packages", "settings get global adb_enabled", "am force-stop com.app", "inputmethod"))
            assertNull(command, HiddenScreenCommands.redirect(command))
    }

    @Test fun onlyPureLooksAtWindowsAndDisplaysAreReads() {
        for (command in listOf("dumpsys activity activities", "dumpsys display", "dumpsys window displays")) assertTrue(command, HiddenScreenCommands.readsOnly(command))
        for (command in listOf("dumpsys activity", "dumpsys notification", "dumpsys display; reboot", "dumpsys display | grep x /sdcard/private.txt",
            "dumpsys display | head -20", " dumpsys display", "dumpsys display | sh",
            "dumpsys display | grep x > /sdcard/a", "dumpsys display | grep $(reboot)", "dumpsys display | grep `reboot`",
            "dumpsys display && reboot", "dumpsys display\nreboot", "dumpsys display | grep 'a", "dumpsys display | grep x | tee /sdcard/a",
            "dumpsys battery set level 1", "dumpsys power set x")) assertFalse(command, HiddenScreenCommands.readsOnly(command))
    }
}
