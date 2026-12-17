package com.searchbrowser.android.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Cold start as just installed, without and with the Baseline Profile. */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun coldWithoutProfile() = cold(CompilationMode.None())

    @Test
    fun coldWithProfile() = cold(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun cold(mode: CompilationMode) {
        var opened = false
        rule.measureRepeated(
            packageName = APP,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = mode,
            startupMode = StartupMode.COLD,
            iterations = 15,
            setupBlock = {
                // Once a page is open, every later launch restores it: an ordinary day's start.
                if (!opened) {
                    openPage()
                    opened = true
                }
                pressHome()
            },
        ) {
            startActivityAndWait()
        }
    }
}
