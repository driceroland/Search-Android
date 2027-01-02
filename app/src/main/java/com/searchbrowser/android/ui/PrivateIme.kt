package com.searchbrowser.android.ui

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

internal fun withPrivateImeFlag(imeOptions: Int, isPrivate: Boolean): Int =
    if (isPrivate) imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else imeOptions

/** Keep the input connection stable while typing, and restart it when the tab mode changes. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PrivateImeField(isPrivate: Boolean, content: @Composable () -> Unit) {
    val interceptor = remember(isPrivate) {
        PlatformTextInputInterceptor { request, next ->
            next.startInputMethod(object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    // Compose sets the action and flags when it creates the connection.
                    val connection = request.createInputConnection(outAttributes)
                    outAttributes.imeOptions = withPrivateImeFlag(outAttributes.imeOptions, isPrivate)
                    return connection
                }
            })
        }
    }
    InterceptPlatformTextInput(interceptor = interceptor, content = content)
}
