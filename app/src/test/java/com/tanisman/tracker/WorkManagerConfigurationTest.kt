package com.tanisman.tracker

import com.google.common.truth.Truth.assertThat
import androidx.work.Configuration
import org.junit.Test

/**
 * The manifest removes WorkManager's own initialiser so Hilt can inject worker
 * dependencies. That trade only works if the application supplies the
 * configuration itself — and if it does not, every background job fails where
 * nobody is looking.
 */
class WorkManagerConfigurationTest {

    @Test
    fun `the application provides a WorkManager configuration`() {
        assertThat(Configuration.Provider::class.java.isAssignableFrom(TrackerApp::class.java))
            .isTrue()
    }
}
