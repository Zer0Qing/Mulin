package io.zer0.muse.data.agentbot

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object BotLiveLedgerMigration {
    val MIGRATION_160_161 = object : Migration(160, 161) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE bot_live_receipts (
                    receiptId TEXT NOT NULL PRIMARY KEY,
                    taskId TEXT NOT NULL, botId TEXT NOT NULL, originSessionId TEXT NOT NULL,
                    requestMessageId TEXT NOT NULL, runId TEXT NOT NULL, revision INTEGER NOT NULL,
                    spaceId TEXT NOT NULL, generation INTEGER NOT NULL, processId TEXT NOT NULL,
                    controlSequence INTEGER NOT NULL, stateVersion INTEGER NOT NULL, attempt INTEGER NOT NULL,
                    fenceToken INTEGER NOT NULL, enabledEpoch INTEGER NOT NULL, autoEpoch INTEGER NOT NULL,
                    source TEXT NOT NULL, callId TEXT NOT NULL, sourceKey TEXT, stage TEXT NOT NULL,
                    fact TEXT, exitCode INTEGER, registeredAt INTEGER NOT NULL, expiresAt INTEGER NOT NULL,
                    settledAt INTEGER, manual INTEGER NOT NULL, followUpGoal TEXT, requestDigest TEXT,
                    approvalControlSequence INTEGER, nextStep TEXT, deliveredAt INTEGER,
                    FOREIGN KEY(taskId) REFERENCES bot_live_tasks(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_bot_live_receipts_taskId_runId_source_callId ON bot_live_receipts (taskId, runId, source, callId)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_bot_live_receipts_processId_source_sourceKey ON bot_live_receipts (processId, source, sourceKey)",
            )
            db.execSQL("CREATE INDEX index_bot_live_receipts_generation_stage ON bot_live_receipts (generation, stage)")
        }
    }

    val MIGRATION_159_160 = object : Migration(159, 160) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE bot_tasks ADD COLUMN native_live INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE bot_approvals ADD COLUMN native_live_state_version INTEGER")
            db.execSQL(
                """
                CREATE TABLE bot_live_inputs (
                    messageId TEXT NOT NULL PRIMARY KEY, botId TEXT NOT NULL, originSessionId TEXT NOT NULL,
                    spaceId TEXT NOT NULL, requestRevision INTEGER NOT NULL, messageSequence INTEGER NOT NULL,
                    generation INTEGER NOT NULL, processId TEXT NOT NULL,
                    FOREIGN KEY(messageId) REFERENCES messages(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE bot_live_tasks (
                    taskId TEXT NOT NULL PRIMARY KEY, botId TEXT NOT NULL, originSessionId TEXT NOT NULL,
                    requestMessageId TEXT NOT NULL, runId TEXT NOT NULL, revision INTEGER NOT NULL,
                    spaceId TEXT NOT NULL, generation INTEGER NOT NULL, requestRevision INTEGER NOT NULL,
                    processId TEXT NOT NULL, phase TEXT NOT NULL, stateVersion INTEGER NOT NULL,
                    controlSequence INTEGER NOT NULL, appliedSequence INTEGER NOT NULL,
                    lastInputSequence INTEGER NOT NULL, confirmedSteps INTEGER NOT NULL,
                    lastConfirmedStepId TEXT, unresolvedActions INTEGER NOT NULL, revoked INTEGER NOT NULL,
                    eventSequence INTEGER NOT NULL, lastProgressSequence INTEGER NOT NULL, reviewStateVersion INTEGER,
                    updatedAt INTEGER NOT NULL,
                    FOREIGN KEY(taskId) REFERENCES bot_tasks(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX index_bot_live_tasks_botId_originSessionId_spaceId ON bot_live_tasks (botId, originSessionId, spaceId)",
            )
            db.execSQL("CREATE UNIQUE INDEX index_bot_live_tasks_requestMessageId ON bot_live_tasks (requestMessageId)")
            db.execSQL(
                """
                CREATE TABLE bot_live_commands (
                    taskId TEXT NOT NULL, sequence INTEGER NOT NULL, kind TEXT NOT NULL, sourceId TEXT NOT NULL,
                    sourceMessageId TEXT, inputRevision INTEGER, status TEXT NOT NULL, claimToken TEXT,
                    receivedAt INTEGER NOT NULL, settledAt INTEGER, phaseBeforeFreeze TEXT,
                    PRIMARY KEY(taskId, sequence),
                    FOREIGN KEY(taskId) REFERENCES bot_live_tasks(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX index_bot_live_commands_taskId_sourceId ON bot_live_commands (taskId, sourceId)")
            db.execSQL("CREATE INDEX index_bot_live_commands_sourceId ON bot_live_commands (sourceId)")
            db.execSQL(
                """
                CREATE TABLE bot_live_actions (
                    taskId TEXT NOT NULL, actionId TEXT NOT NULL, kind TEXT NOT NULL, actionDigest TEXT NOT NULL,
                    runId TEXT NOT NULL, revision INTEGER NOT NULL, generation INTEGER NOT NULL,
                    processId TEXT NOT NULL, controlSequence INTEGER NOT NULL, stateVersion INTEGER NOT NULL,
                    status TEXT NOT NULL, confirmationId TEXT NOT NULL, approvalId TEXT,
                    approvalExpiresAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL,
                    PRIMARY KEY(taskId, actionId),
                    FOREIGN KEY(taskId) REFERENCES bot_live_tasks(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX index_bot_live_actions_taskId_kind_actionDigest ON bot_live_actions (taskId, kind, actionDigest)",
            )
            db.execSQL("CREATE UNIQUE INDEX index_bot_live_actions_approvalId ON bot_live_actions (approvalId)")
            db.execSQL(
                """
                CREATE TABLE bot_live_progress (
                    eventId TEXT NOT NULL PRIMARY KEY, taskId TEXT NOT NULL, runId TEXT NOT NULL,
                    revision INTEGER NOT NULL, generation INTEGER NOT NULL, stateVersion INTEGER NOT NULL,
                    sequence INTEGER NOT NULL, kind TEXT NOT NULL, milestone TEXT NOT NULL, createdAt INTEGER NOT NULL,
                    deliveredAt INTEGER, superseded INTEGER NOT NULL,
                    FOREIGN KEY(taskId) REFERENCES bot_live_tasks(taskId) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX index_bot_live_progress_taskId_sequence ON bot_live_progress (taskId, sequence)")
            db.execSQL(
                "CREATE UNIQUE INDEX index_bot_live_progress_taskId_stateVersion_kind_milestone ON bot_live_progress (taskId, stateVersion, kind, milestone)",
            )
        }
    }
}
