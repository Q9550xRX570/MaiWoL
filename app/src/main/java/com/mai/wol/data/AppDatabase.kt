package com.mai.wol.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [DeviceEntity::class, ScheduleEntity::class], version = 13, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    protected abstract fun rawDeviceDao(): DeviceDao
    abstract fun scheduleDao(): ScheduleDao

    private val encryptedDeviceDao by lazy { EncryptedDeviceDao(rawDeviceDao(), SecretCipher.keystore) }

    fun deviceDao(): EncryptedDeviceDao = encryptedDeviceDao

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
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `statusProtocol` TEXT NOT NULL DEFAULT 'TCP'")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `relayDeviceId` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `relayCommand` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `devices` ADD COLUMN `extraCommands` TEXT NOT NULL DEFAULT ''")
            }
        }

        // Until now TCP was only the default, never a choice, so it becomes the automatic setting.
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE `devices` SET `statusProtocol` = 'AUTO' WHERE `statusProtocol` = 'TCP'")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
            MIGRATION_12_13
        )

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "wol_database"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
