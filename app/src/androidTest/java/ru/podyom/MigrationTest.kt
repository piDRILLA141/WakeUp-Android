package ru.podyom

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import ru.podyom.data.RuntimeDatabase

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule val helper=MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),RuntimeDatabase::class.java)
    @Test fun versionTwoAlarmsAndChecksSurviveGroupMigration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
        val name = "group-migration-test"
        context.deleteDatabase(name)
        helper.createDatabase(context.getDatabasePath(name).absolutePath, 2).apply {
            execSQL("INSERT INTO alarms(id,json) VALUES ('alarm','{}')")
            execSQL("INSERT INTO runs(id,alarmId,state,eventAt,json) VALUES ('run','alarm','WAKE_CHECK_ACTIVE',12345,'{}')")
            close()
        }
        val room = androidx.room.Room.databaseBuilder(context, RuntimeDatabase::class.java, name)
            .addMigrations(RuntimeDatabase.MIGRATION_2_3, RuntimeDatabase.MIGRATION_3_4, RuntimeDatabase.MIGRATION_4_5).allowMainThreadQueries().build()
        try {
                val db = room.openHelper.writableDatabase
                db.query("SELECT id FROM alarms").use { assertTrue(it.moveToFirst()); assertEquals("alarm", it.getString(0)) }
                db.query("SELECT state FROM runs").use { assertTrue(it.moveToFirst()); assertEquals("WAKE_CHECK_ACTIVE", it.getString(0)) }
                db.query("SELECT COUNT(*) FROM alarm_groups").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
            } finally { room.close() }
    }

    @Test fun versionFourUpgradeKeepsBothHistoryAndTheCurrentCheck() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.createDeviceProtectedStorageContext()
        val name = "run-index-migration-test"
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name).absolutePath
        helper.createDatabase(path, 4).use { database ->
            database.execSQL("INSERT INTO runs(id,alarmId,state,eventAt,json,diagnostic) VALUES ('check','a','WAKE_CHECK_ACTIVE',5000,'{}','pending')")
            database.execSQL("INSERT INTO runs(id,alarmId,state,eventAt,json) VALUES ('old','a','COMPLETED',4000,'{}')")
            database.execSQL("INSERT INTO media_defaults(id,privateKey) VALUES (1,'media-profile')")
        }
        helper.runMigrationsAndValidate(path, 5, true, RuntimeDatabase.MIGRATION_4_5).use { database ->
            database.query("SELECT state,eventAt,diagnostic FROM runs ORDER BY eventAt").use { rows ->
                assertTrue(rows.moveToNext())
                assertEquals("COMPLETED", rows.getString(0))
                assertEquals(4000L, rows.getLong(1))
                assertTrue(rows.moveToNext())
                assertEquals("WAKE_CHECK_ACTIVE", rows.getString(0))
                assertEquals(5000L, rows.getLong(1))
                assertEquals("pending", rows.getString(2))
                assertFalse(rows.moveToNext())
            }
            database.query("SELECT privateKey FROM media_defaults WHERE id = 1").use { rows ->
                assertTrue(rows.moveToFirst())
                assertEquals("media-profile", rows.getString(0))
            }
        }
    }

    @Test fun versionOneRunSurvivesUpgrade() {
        helper.createDatabase("migration-test",1).apply {
            execSQL("INSERT INTO runs(id,alarmId,state,eventAt,json) VALUES ('run','alarm','WAITING_WAKE_CHECK',12345,'{}')")
            close()
        }
        helper.runMigrationsAndValidate("migration-test",2,true,RuntimeDatabase.MIGRATION_1_2).use {db->
            db.query("SELECT state,eventAt,diagnostic FROM runs WHERE id='run'").use {cursor->
                assertTrue(cursor.moveToFirst());assertEquals("WAITING_WAKE_CHECK",cursor.getString(0));assertEquals(12345L,cursor.getLong(1));assertEquals("",cursor.getString(2))
            }
        }
    }
}
