package com.searchbrowser.android.baselineprofile

import android.content.Intent
import android.net.Uri
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

internal const val APP = "com.searchbrowser.android"
private const val WAIT = 5_000L

/** Past the welcome and onto a page, the way a link from another app arrives. */
internal fun MacrobenchmarkScope.openPage() {
    startActivityAndWait(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).setPackage(APP),
    )
    device.wait(Until.hasObject(By.desc(TABS)), WAIT)
}

/** What a person does in the first minute: scroll, type, look at their tabs, open Settings. */
internal fun MacrobenchmarkScope.firstMinute() {
    val middle = device.displayWidth / 2
    device.swipe(middle, device.displayHeight * 7 / 10, middle, device.displayHeight * 3 / 10, 12)
    device.swipe(middle, device.displayHeight * 3 / 10, middle, device.displayHeight * 7 / 10, 12)
    device.waitForIdle()

    device.findObject(By.text("example.com"))?.click()
    device.wait(Until.findObject(By.clazz("android.widget.EditText")), WAIT)?.text = "wiki"
    device.waitForIdle()
    device.pressBack()
    device.pressBack()

    device.wait(Until.findObject(By.desc(TABS)), WAIT)?.click()
    device.wait(Until.findObject(By.desc("More")), WAIT)?.click()
    device.wait(Until.findObject(By.text("Settings")), WAIT)?.click()
    device.wait(Until.hasObject(By.text("Done")), WAIT)
    device.findObject(By.scrollable(true))?.fling(Direction.DOWN)
    device.findObject(By.text("Done"))?.click()
    device.waitForIdle()
}

private val TABS: Pattern = Pattern.compile("Tabs \\(\\d+\\)")
