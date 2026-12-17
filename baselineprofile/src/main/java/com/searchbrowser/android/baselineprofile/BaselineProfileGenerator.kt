package com.searchbrowser.android.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Writes the app's Baseline Profile: `./gradlew :app:generateBaselineProfile` with an emulator running. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    /** Opening the app and a link: also decides what sits first in the app's code file. */
    @Test
    fun startup() = rule.collect(packageName = APP, includeInStartupProfile = true) {
        pressHome()
        startActivityAndWait()
        openPage()
    }

    @Test
    fun everyday() = rule.collect(packageName = APP) {
        openPage()
        firstMinute()
    }
}
