package io.zer0.muse.tools

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File

class ToolCheckpointRule : TestRule {
    private val directory = TemporaryFolder()

    override fun apply(base: Statement, description: Description): Statement = directory.apply(
        object : Statement() {
            override fun evaluate() {
                val store = PendingToolCallStore
                val previousFile = checkpointFileField.get(store) as? File
                val previousCipher = store.persistenceCipher
                try {
                    val context = mockk<Context>()
                    every { context.applicationContext } returns context
                    every { context.filesDir } returns directory.root
                    store.persistenceCipher = FixtureCipher
                    store.init(context)
                    base.evaluate()
                } finally {
                    store.persistenceCipher = previousCipher
                    checkpointFileField.set(store, previousFile)
                }
            }
        },
        description,
    )

    private object FixtureCipher : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = plain

        override suspend fun decrypt(stored: String): String = stored
    }

    private companion object {
        val checkpointFileField = PendingToolCallStore::class.java.getDeclaredField("fileRef").apply {
            isAccessible = true
        }
    }
}
