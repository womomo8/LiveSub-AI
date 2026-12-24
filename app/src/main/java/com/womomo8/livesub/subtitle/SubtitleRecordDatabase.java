
package com.womomo8.livesub.subtitle;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.List;

/**
 * 字幕记录的 SQLite 持久化存储。
 *
 * 只保存 SubtitleRecord。
 * 不保存活动 ASR 会话、识别片段状态或时间轴调度状态。
 *
 * 所有写入均为同步数据库操作。
 * 写入失败时抛出异常，不静默丢弃持久化错误。
 */
public final class SubtitleRecordDatabase extends SQLiteOpenHelper {

    private static final String DATABASE_NAME =
            "livesub_subtitles.db";

    private static final int DATABASE_VERSION = 1;

    private static final String TABLE_RECORDS =
            "subtitle_records";

    private static final String COLUMN_SUBTITLE_ID =
            "subtitle_id";

    private static final String COLUMN_SESSION_ID =
            "session_id";

    private static final String COLUMN_GENERATION =
            "generation";

    private static final String COLUMN_SOURCE_ID =
            "source_id";

    private static final String COLUMN_START_TIME_US =
            "start_time_us";

    private static final String COLUMN_END_TIME_US =
            "end_time_us";

    private static final String COLUMN_ENGLISH_TEXT =
            "english_text";

    private static final String COLUMN_CHINESE_TEXT =
            "chinese_text";

    private static final String COLUMN_ENGLISH_STATUS =
            "english_status";

    private static final String COLUMN_CHINESE_STATUS =
            "chinese_status";

    private static final String COLUMN_SUBTITLE_VERSION =
            "subtitle_version";

    private static final String COLUMN_CREATED_AT =
            "created_at";

    private static final String COLUMN_UPDATED_AT =
            "updated_at";

    public SubtitleRecordDatabase(Context context) {
        super(
                context.getApplicationContext(),
                DATABASE_NAME,
                null,
                DATABASE_VERSION
        );
    }

    @Override
    public void onCreate(SQLiteDatabase database) {

        database.execSQL(
                "CREATE TABLE " + TABLE_RECORDS + " ("
                        + COLUMN_SUBTITLE_ID
                        + " TEXT PRIMARY KEY NOT NULL, "

                        + COLUMN_SESSION_ID
                        + " TEXT NOT NULL, "

                        + COLUMN_GENERATION
                        + " INTEGER NOT NULL, "

                        + COLUMN_SOURCE_ID
                        + " TEXT, "

                        + COLUMN_START_TIME_US
                        + " INTEGER NOT NULL, "

                        + COLUMN_END_TIME_US
                        + " INTEGER NOT NULL, "

                        + COLUMN_ENGLISH_TEXT
                        + " TEXT NOT NULL, "

                        + COLUMN_CHINESE_TEXT
                        + " TEXT, "

                        + COLUMN_ENGLISH_STATUS
                        + " TEXT NOT NULL, "

                        + COLUMN_CHINESE_STATUS
                        + " TEXT NOT NULL, "

                        + COLUMN_SUBTITLE_VERSION
                        + " INTEGER NOT NULL, "

                        + COLUMN_CREATED_AT
                        + " INTEGER NOT NULL, "

                        + COLUMN_UPDATED_AT
                        + " INTEGER NOT NULL"
                        + ")"
        );

        database.execSQL(
                "CREATE INDEX subtitle_records_session_index "
                        + "ON " + TABLE_RECORDS
                        + " ("
                        + COLUMN_SESSION_ID
                        + ", "
                        + COLUMN_GENERATION
                        + ")"
        );

        database.execSQL(
                "CREATE INDEX subtitle_records_created_index "
                        + "ON " + TABLE_RECORDS
                        + " ("
                        + COLUMN_CREATED_AT
                        + ")"
        );
    }

    @Override
    public void onUpgrade(
            SQLiteDatabase database,
            int oldVersion,
            int newVersion) {

        /*
         * 禁止自动删除旧表或旧记录。
         *
         * 将来数据库结构发生变化时，
         * 必须在这里提供明确、可验证的数据迁移。
         */
        throw new IllegalStateException(
                "Subtitle database migration required: "
                        + oldVersion
                        + " -> "
                        + newVersion
        );
    }

    /**
     * 保存或更新一条完整字幕记录。
     *
     * subtitleId 是主键。
     * 同一字幕记录的后续更新覆盖原记录，
     * 不会产生重复字幕。
     */
    public synchronized void save(SubtitleRecord record) {

        if (record == null) {
            throw new IllegalArgumentException(
                    "SubtitleRecord is required"
            );
        }

        ContentValues values = new ContentValues();

        values.put(
                COLUMN_SUBTITLE_ID,
                record.subtitleId
        );

        values.put(
                COLUMN_SESSION_ID,
                record.sessionId
        );

        values.put(
                COLUMN_GENERATION,
                record.generation
        );

        values.put(
                COLUMN_SOURCE_ID,
                record.sourceId
        );

        values.put(
                COLUMN_START_TIME_US,
                record.startTimeUs
        );

        values.put(
                COLUMN_END_TIME_US,
                record.endTimeUs
        );

        values.put(
                COLUMN_ENGLISH_TEXT,
                record.englishText
        );

        values.put(
                COLUMN_CHINESE_TEXT,
                record.chineseText
        );

        values.put(
                COLUMN_ENGLISH_STATUS,
                record.englishStatus.name()
        );

        values.put(
                COLUMN_CHINESE_STATUS,
                record.chineseStatus.name()
        );

        values.put(
                COLUMN_SUBTITLE_VERSION,
                record.subtitleVersion
        );

        values.put(
                COLUMN_CREATED_AT,
                record.createdAt
        );

        values.put(
                COLUMN_UPDATED_AT,
                record.updatedAt
        );

        long rowId = getWritableDatabase().insertWithOnConflict(
                TABLE_RECORDS,
                null,
                values,
                SQLiteDatabase.CONFLICT_REPLACE
        );

        if (rowId == -1L) {
            throw new SQLException(
                    "Unable to persist subtitle record: "
                            + record.subtitleId
            );
        }
    }

    /**
     * 加载全部已保存字幕记录。
     *
     * 按创建时间升序恢复。
     * 不恢复任何活动会话或 ASR 片段状态。
     */
    public synchronized List<SubtitleRecord> loadAll() {

        List<SubtitleRecord> records = new ArrayList<>();

        String[] columns = {
                COLUMN_SUBTITLE_ID,
                COLUMN_SESSION_ID,
                COLUMN_GENERATION,
                COLUMN_SOURCE_ID,
                COLUMN_START_TIME_US,
                COLUMN_END_TIME_US,
                COLUMN_ENGLISH_TEXT,
                COLUMN_CHINESE_TEXT,
                COLUMN_ENGLISH_STATUS,
                COLUMN_CHINESE_STATUS,
                COLUMN_SUBTITLE_VERSION,
                COLUMN_CREATED_AT,
                COLUMN_UPDATED_AT
        };

        Cursor cursor = getReadableDatabase().query(
                TABLE_RECORDS,
                columns,
                null,
                null,
                null,
                null,
                COLUMN_CREATED_AT + " ASC, rowid ASC"
        );

        try {
            while (cursor.moveToNext()) {

                SubtitleRecord record = new SubtitleRecord(
                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_SUBTITLE_ID
                                )
                        ),

                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_SESSION_ID
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_GENERATION
                                )
                        ),

                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_SOURCE_ID
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_START_TIME_US
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_END_TIME_US
                                )
                        ),

                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_ENGLISH_TEXT
                                )
                        ),

                        cursor.getString(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_CHINESE_TEXT
                                )
                        ),

                        SubtitleRecord.EnglishStatus.valueOf(
                                cursor.getString(
                                        cursor.getColumnIndexOrThrow(
                                                COLUMN_ENGLISH_STATUS
                                        )
                                )
                        ),

                        SubtitleRecord.ChineseStatus.valueOf(
                                cursor.getString(
                                        cursor.getColumnIndexOrThrow(
                                                COLUMN_CHINESE_STATUS
                                        )
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_SUBTITLE_VERSION
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_CREATED_AT
                                )
                        ),

                        cursor.getLong(
                                cursor.getColumnIndexOrThrow(
                                        COLUMN_UPDATED_AT
                                )
                        )
                );

                records.add(record);
            }

        } finally {
            cursor.close();
        }

        return records;
    }
}
