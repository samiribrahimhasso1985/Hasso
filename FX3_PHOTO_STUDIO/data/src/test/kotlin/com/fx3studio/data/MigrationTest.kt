package com.fx3studio.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.fx3studio.data.db.StudioDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Upgrading from 1.0 (schema v1) must keep every photo/customer row and add the AI usage table. */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), StudioDatabase::class.java)

    @Test fun migrate1To2KeepsData() {
        helper.createDatabase("mig.db", 1).apply {
            execSQL("INSERT INTO customers (id, name, phone, email, notes, createdAt) VALUES (1, 'Layla', '', '', '', 1)")
            execSQL("INSERT INTO photos (id, originalPath, previewPath, workingPath, editedPath, fileName, mimeType, isRaw, width, height, sizeBytes, capturedAt, importedAt, customerId, sessionId, favorite, rating, editJson, qualityScore, sharpness, dHash, burstId, source, tags) " +
                "VALUES (7, '/o/a.jpg', NULL, NULL, NULL, 'a.jpg', 'image/jpeg', 0, 10, 10, 100, 1, 1, 1, NULL, 1, 0, '{\"filterId\":\"teal_orange\"}', NULL, NULL, NULL, NULL, 'IMPORT', '')")
            close()
        }
        val db = helper.runMigrationsAndValidate("mig.db", 2, true, StudioDatabase.MIGRATION_1_2)
        db.query("SELECT fileName, editJson, favorite FROM photos WHERE id = 7").use { c ->
            c.moveToFirst(); assertEquals("a.jpg", c.getString(0)); assertEquals("{\"filterId\":\"teal_orange\"}", c.getString(1)); assertEquals(1, c.getInt(2))
        }
        db.query("SELECT COUNT(*) FROM ai_usage").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.close()
        val v3 = helper.runMigrationsAndValidate("mig.db", 3, true)
        v3.query("SELECT COUNT(*) FROM photos").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        v3.execSQL("INSERT INTO bookings (customerId, sessionTypeId, startAt, endAt, status, notes, reminderMinutesBefore, studioSessionId) VALUES (1, NULL, 1, 2, 'CONFIRMED', '', 60, NULL)")
        v3.execSQL("INSERT INTO ai_usage (timestamp, provider, model, task, inputTokens, outputTokens, costUsd, durationMs, ok, error) VALUES (1, 'claude', 'm', 't', 1, 1, NULL, 5, 1, NULL)")
        v3.close()
    }
}
