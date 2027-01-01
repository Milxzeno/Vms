package com.localvm.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        VirtualMachineEntity::class,
        SnapshotEntity::class,
        GuestImageEntity::class,
        VMResourceEntity::class,
        VMEventEntity::class,
        VMConfigurationEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class LocalVmDatabase : RoomDatabase() {
    abstract fun virtualMachineDao(): VirtualMachineDao
    abstract fun guestImageDao(): GuestImageDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun vmResourceDao(): VMResourceDao
    abstract fun vmEventDao(): VMEventDao

    companion object {
        private const val DATABASE_NAME = "localvm_metadata.db"

        /**
         * Example forward migration placeholder for Phase 2 schema additions.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("PRAGMA foreign_keys=ON;")
            }
        }

        @Volatile
        private var INSTANCE: LocalVmDatabase? = null

        fun getInstance(context: Context): LocalVmDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocalVmDatabase::class.java,
                    DATABASE_NAME
                )
                    .addCallback(object : Callback() {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            super.onConfigure(db)
                            db.setForeignKeyConstraintsEnabled(true)
                        }

                        override fun onOpen(db: SupportSQLiteDatabase) {
                            super.onOpen(db)
                            runCatching {
                                db.query("PRAGMA quick_check;").use { cursor ->
                                    if (cursor.moveToFirst()) {
                                        cursor.getString(0)
                                    }
                                }
                            }
                        }
                    })
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
