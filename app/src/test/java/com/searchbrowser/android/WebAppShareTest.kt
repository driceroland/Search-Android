package com.searchbrowser.android

import com.searchbrowser.android.data.ShareFamily
import com.searchbrowser.android.data.SharedFields
import com.searchbrowser.android.data.WebAppShareForms
import com.searchbrowser.android.data.WebAppShareTarget
import com.searchbrowser.android.data.WebAppManifests
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAppShareTest {

    private val page = "https://app.example.com/app/home"
    private val manifestUrl = "https://app.example.com/app/manifest.json"

    private fun target(json: String): WebAppShareTarget? =
        WebAppManifests.parse("""{ "name": "A", "start_url": "/app/", "scope": "/app/", "display": "standalone", "share_target": $json }""", manifestUrl, page)!!.shareTarget

    @Test
    fun readsAGetTarget() {
        val t = target("""{ "action": "share?from=pwa", "params": { "title": "t", "text": "body", "url": "link" } }""")!!
        assertEquals("https://app.example.com/app/share?from=pwa", t.action)
        assertFalse(t.post)
        assertFalse(t.multipart)
        assertEquals(setOf(ShareFamily.TEXT), WebAppShareForms.families(t))
        val fields = WebAppShareForms.fields(t, SharedFields("A & B", "hello world", "https://x.test/?a=1"))
        assertEquals(
            "https://app.example.com/app/share?t=A+%26+B&body=hello+world&link=https%3A%2F%2Fx.test%2F%3Fa%3D1",
            WebAppShareForms.getUrl(t, fields),
        )
    }

    @Test
    fun readsAMultipartTargetWithFiles() {
        val t = target(
            """{ "action": "/app/receive", "method": "post", "enctype": "multipart/form-data",
                 "params": { "text": "caption", "files": [ { "name": "photos", "accept": ["image/*", ".heic"] }, { "name": "doc", "accept": "application/pdf" } ] } }""",
        )!!
        assertTrue(t.post)
        assertTrue(t.multipart)
        assertEquals(setOf(ShareFamily.TEXT, ShareFamily.IMAGE, ShareFamily.FILE), WebAppShareForms.families(t))
        assertEquals("photos", WebAppShareForms.fieldFor(t, "image/png", "a.png"))
        assertEquals("photos", WebAppShareForms.fieldFor(t, "application/octet-stream", "IMG_1.HEIC"))
        assertEquals("doc", WebAppShareForms.fieldFor(t, "application/pdf", "x.pdf"))
        assertNull(WebAppShareForms.fieldFor(t, "video/mp4", "clip.mp4"))
    }

    @Test
    fun invalidTargetsAreDropped() {
        // Outside the app's scope, or on another site.
        assertNull(target("""{ "action": "/elsewhere/share", "params": { "text": "t" } }"""))
        assertNull(target("""{ "action": "https://evil.example.net/app/share", "params": { "text": "t" } }"""))
        // Files need POST multipart; GET can't be multipart; unknown methods are rejected.
        assertNull(target("""{ "action": "s", "method": "POST", "params": { "files": { "name": "f", "accept": "image/*" } } }"""))
        assertNull(target("""{ "action": "s", "enctype": "multipart/form-data", "params": { "text": "t" } }"""))
        assertNull(target("""{ "action": "s", "method": "PUT", "params": { "text": "t" } }"""))
        // Nothing to receive.
        assertNull(target("""{ "action": "s", "params": {} }"""))
        assertNotNull(target("""{ "action": "s", "method": "POST", "params": { "url": "u" } }"""))
    }

    @Test
    fun linksGoToTheUrlField() {
        val all = WebAppShareTarget(action = "https://a/s", title = "title", text = "text", url = "url")
        val split = WebAppShareForms.split(all, "Subject", "Look at this https://news.example/story?id=4.")
        assertEquals(SharedFields("Subject", "Look at this", "https://news.example/story?id=4"), split)

        // No url field: the link stays in the text.
        val noUrl = all.copy(url = null)
        assertEquals("Look https://x.test/a", WebAppShareForms.split(noUrl, null, "Look https://x.test/a").text)

        // Only a url field: just the link.
        val onlyUrl = WebAppShareTarget(action = "https://a/s", url = "u")
        assertEquals(SharedFields(null, null, "https://x.test/a"), WebAppShareForms.split(onlyUrl, "S", "see https://x.test/a"))

        // Only a title field: text has nowhere else to go.
        val onlyTitle = WebAppShareTarget(action = "https://a/s", title = "t")
        assertEquals(SharedFields("plain words", null, null), WebAppShareForms.split(onlyTitle, null, "plain words"))
    }

    @Test
    fun linksLeaveTheirPunctuationBehind() {
        assertEquals("http://localhost:8080/plain.html", WebAppShareForms.linkIn("see (http://localhost:8080/plain.html)."))
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", WebAppShareForms.linkIn("Read https://en.wikipedia.org/wiki/Foo_(bar), ok"))
        assertEquals("https://x.test/a?b=1", WebAppShareForms.linkIn("\"https://x.test/a?b=1\"!"))
        assertEquals("https://x.test/a", WebAppShareForms.linkIn("[https://x.test/a]"))
        assertEquals("HTTPS://X.test/", WebAppShareForms.linkIn("go HTTPS://X.test/;"))
        assertNull(WebAppShareForms.linkIn("no link here, http:// alone"))
        assertNull(WebAppShareForms.linkIn("plain words"))
    }

    @Test
    fun textAroundALinkStaysReadable() {
        val all = target("""{ "action": "/app/s", "params": { "title": "t", "text": "x", "url": "u" } }""")!!
        fun rest(text: String) = WebAppShareForms.split(all, null, text).text
        assertEquals("Read this", rest("Read this (https://x.test/a)."))
        assertEquals("see, then reply.", rest("see https://x.test/a/b, then reply."))
        assertEquals("Check this out", rest("Check this out: https://x.test/"))
        assertEquals("Look at [this] page!", rest("Look at [this] https://x.test/ page!"))
        assertNull(rest("https://x.test/a"))
        assertNull(rest("(https://x.test/a)."))
        assertEquals("https://x.test/a/b", WebAppShareForms.split(all, null, "see https://x.test/a/b, then reply.").url)
    }

    @Test
    fun everyFileTypeMeansEveryFileFamily() {
        val t = WebAppShareTarget(action = "https://a/s", post = true, multipart = true, files = listOf(com.searchbrowser.android.data.WebAppShareFiles("f", listOf("*/*"))))
        assertEquals(setOf(ShareFamily.IMAGE, ShareFamily.VIDEO, ShareFamily.AUDIO, ShareFamily.FILE), WebAppShareForms.families(t))
        assertEquals("f", WebAppShareForms.fieldFor(t, "text/csv", "a.csv"))
    }
}
