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

@Database(entities = [DeviceEntity::class, ScheduleEntity::class], version = 10, exportSchema = false)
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

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `tvClientKey` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `tvCertificate` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return it }
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wol_database"
                )
                    .addMigrations(MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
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
