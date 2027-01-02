package com.searchbrowser.android

import android.Manifest
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.searchbrowser.android.data.Choice
import com.searchbrowser.android.data.SitePrefs
import com.searchbrowser.android.data.Sites
import com.searchbrowser.android.design.tr

internal fun captureChoices(resources: Array<out String>, prefs: SitePrefs): List<Pair<String, Choice>> =
    resources.mapNotNull { resource ->
        val choice = when (resource) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> prefs.camera ?: Choice.ASK
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> prefs.microphone ?: Choice.ASK
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> Choice.ALLOW
            else -> return@mapNotNull null
        }
        if (choice == Choice.DENY) null else resource to choice
    }

/** Mediates website capture requests and the corresponding Android permissions. */
internal class WebMediaPermissions(private val activity: AppCompatActivity) {
    private data class Request(
        val web: PermissionRequest,
        val resources: List<String>,
        val isCurrent: () -> Boolean,
    )

    private var pending: Request? = null
    private var dialog: AlertDialog? = null
    private var askingAndroid = false
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askingAndroid = false
        pending?.let(::complete)
    }

    fun request(web: PermissionRequest, private: Boolean = false, isCurrent: () -> Boolean) {
        val origin = web.origin
        if (pending != null || askingAndroid || origin.host == null ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            web.deny()
            return
        }

        val prefs = Sites.prefs(origin.toString(), private = private)
        val choices = captureChoices(web.resources, prefs)
        if (choices.isEmpty()) {
            web.deny()
            return
        }

        val request = Request(web, choices.map { it.first }, isCurrent)
        pending = request
        val captureToAsk = choices.filter { it.second == Choice.ASK }.map { it.first }.toSet()
        if (captureToAsk.isEmpty()) {
            requestAndroidPermissions(request)
            return
        }

        val devices = when {
            captureToAsk.size > 1 -> tr("camera and microphone")
            PermissionRequest.RESOURCE_VIDEO_CAPTURE in captureToAsk -> tr("camera")
            else -> tr("microphone")
        }
        dialog = AlertDialog.Builder(activity)
            .setMessage(tr("%s wants to use your %s.", origin.toString(), devices))
            .setPositiveButton(tr("Allow")) { _, _ ->
                dialog = null
                requestAndroidPermissions(request)
            }
            .setNegativeButton(tr("Deny")) { _, _ -> deny(request) }
            .setOnCancelListener { deny(request) }
            .show()
    }

    private fun requestAndroidPermissions(request: Request) {
        if (pending !== request) return
        if (!request.isCurrent()) {
            deny(request)
            return
        }
        val missing = request.resources.mapNotNull(::androidPermission).filterNot(::isGranted)
        if (missing.isEmpty()) {
            complete(request)
            return
        }
        askingAndroid = true
        launcher.launch(missing.toTypedArray())
    }

    private fun complete(request: Request) {
        val allowed = request.resources.filter { androidPermission(it)?.let(::isGranted) ?: true }
        if (allowed.isEmpty() || !request.isCurrent()) {
            deny(request)
        } else {
            pending = null
            request.web.grant(allowed.toTypedArray())
        }
    }

    fun cancel(web: PermissionRequest) {
        if (pending?.web !== web) return
        pending = null
        dialog?.dismiss()
        dialog = null
    }

    fun close() {
        pending?.let(::deny)
    }

    private fun deny(request: Request) {
        if (pending !== request) return
        cancel(request.web)
        request.web.deny()
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun androidPermission(resource: String): String? = when (resource) {
        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
        else -> null
    }
}
