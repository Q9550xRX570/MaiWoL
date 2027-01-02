package com.mai.wol.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Database(entities = [DeviceEntity::class, ScheduleEntity::class], version = 14, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun roomDeviceDao(): RoomDeviceDao
    abstract fun scheduleDao(): ScheduleDao

    private val encryptedDeviceDao by lazy { EncryptedDeviceDao(roomDeviceDao(), SecretCipher.keystore) }

    fun deviceDao(): DeviceDao = encryptedDeviceDao

    suspend fun encryptExistingSecrets() {
        if (encryptedDeviceDao.encryptExistingSecrets() == 0) return
        // Düz metin, silinmiş sayfalarda ve WAL dosyasında kalmasın
        withContext(Dispatchers.IO) {
            val db = openHelper.writableDatabase
            db.execSQL("VACUUM")
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `sshAuthType` TEXT NOT NULL DEFAULT 'PASSWORD'")
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `sshPrivateKey` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `sshKeyPassphrase` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `tcpPort` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `sshHostKey` TEXT NOT NULL DEFAULT ''")
            }
        }

        // Two lines of test builds numbered their versions 10 to 13 differently. Version 14 adds whatever
        // the table still lacks, so an update from any of them keeps the devices.
        private val VERSION_14_COLUMNS = mapOf(
            "tvClientKey" to "TEXT NOT NULL DEFAULT ''",
            "tvCertificate" to "TEXT NOT NULL DEFAULT ''",
            "statusProtocol" to "TEXT NOT NULL DEFAULT 'AUTO'",
            "relayDeviceId" to "INTEGER NOT NULL DEFAULT 0",
            "relayCommand" to "TEXT NOT NULL DEFAULT ''",
            "extraCommands" to "TEXT NOT NULL DEFAULT ''"
        )

        private fun migrationTo14(from: Int) = object : Migration(from, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val existing = db.query("PRAGMA table_info(`devices`)").use { cursor ->
                    val name = cursor.getColumnIndexOrThrow("name")
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(name)) }
                }
                VERSION_14_COLUMNS.filterKeys { it !in existing }.forEach { (column, type) ->
                    db.execSQL("ALTER TABLE `devices` ADD COLUMN `$column` $type")
                }
                // Before 13, TCP was only the default, never a choice, so it becomes the automatic setting.
                if (from < 13) db.execSQL("UPDATE `devices` SET `statusProtocol` = 'AUTO' WHERE `statusProtocol` = 'TCP'")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
            migrationTo14(9), migrationTo14(10), migrationTo14(11), migrationTo14(12), migrationTo14(13)
        )

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return it }
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wol_database"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { instance.encryptExistingSecrets() }.onFailure { it.printStackTrace() }
                }
                instance
            }
        }
    }
}
