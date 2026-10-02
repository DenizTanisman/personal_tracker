package com.tanisman.tracker.capture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * ÜR-02 — a shared screenshot used to arrive as an empty capture.
 *
 * The copying itself needs a content resolver and is checked on the device;
 * what is worth pinning here is the naming, because a file saved under the
 * wrong extension is a picture that will not open a year from now.
 */
class SharedImageTest {

    @Test
    fun `known image types keep their own extension`() {
        assertThat(SharedImage.extensionFor("image/png")).isEqualTo("png")
        assertThat(SharedImage.extensionFor("image/webp")).isEqualTo("webp")
        assertThat(SharedImage.extensionFor("image/heic")).isEqualTo("heic")
    }

    @Test
    fun `a type with parameters is still recognised`() {
        assertThat(SharedImage.extensionFor("image/png; charset=binary")).isEqualTo("png")
        assertThat(SharedImage.extensionFor("IMAGE/PNG")).isEqualTo("png")
    }

    @Test
    fun `anything unrecognised is stored as jpg`() {
        assertThat(SharedImage.extensionFor("image/x-something")).isEqualTo("jpg")
        assertThat(SharedImage.extensionFor(null)).isEqualTo("jpg")
    }

    @Test
    fun `only image types are kept`() {
        assertThat(SharedImage.isImage("image/jpeg")).isTrue()
        assertThat(SharedImage.isImage("IMAGE/JPEG")).isTrue()
        assertThat(SharedImage.isImage("text/plain")).isFalse()
        assertThat(SharedImage.isImage("application/pdf")).isFalse()
        assertThat(SharedImage.isImage(null)).isFalse()
    }

    @Test
    fun `the note line carries the path`() {
        assertThat(SharedImage.noteLine("shared/01J.png")).isEqualTo("[görsel: shared/01J.png]")
    }

    @Test
    fun `a text share carries no attachment`() {
        assertThat(SharedText.parse("https://example.org").attachment).isNull()
    }
}
