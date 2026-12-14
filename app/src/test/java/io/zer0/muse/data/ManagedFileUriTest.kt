package io.zer0.muse.data

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ManagedFileUriTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun resolvesOnlyAnExactDirectChildAndSupportsEncodedNames() {
        val parent = temporary.newFolder("drafts")
        val local = File(parent, "中文 #1 100%.jpg")
        val value = Uri.fromFile(local).toString()
        assertEquals(local, managedFileFromUri(parent, value))
        val sibling = temporary.newFolder("drafts-other")
        val unrelated = Uri.fromFile(File(sibling, local.name)).toString()
        assertNull(managedFileFromUri(parent, unrelated))
        assertNull(managedFileFromUri(parent, Uri.fromFile(File(parent, "sub/file.jpg")).toString()))
        assertNull(managedFileFromUri(parent, value.substringBeforeLast("jpg") + "%2Fother"))
        assertNull(managedFileFromUri(parent, "$value?query"))
        assertNull(managedFileFromUri(parent, "$value#fragment"))
        assertNull(managedFileFromUri(parent, "file://foreign/path"))
        assertNull(managedFileFromUri(parent, "content://other/file.jpg"))
    }
}
