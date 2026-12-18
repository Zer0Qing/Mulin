package io.zer0.muse.automation.localadb

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.automation.localadb.LocalWirelessDebugging.SetupResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LocalWirelessDebuggingSetupResultTest {

    private val debugging = LocalWirelessDebugging(
        ApplicationProvider.getApplicationContext<Context>(),
        CoroutineScope(Dispatchers.Unconfined),
    )

    @Test
    fun revokedAuthorizationIsDistinctFromGenericConnectionFailure() {
        assertEquals(
            SetupResult.UNAUTHORIZED,
            debugging.classifyConnectionFailure(IOException("device unauthorized: authentication required")),
        )
        assertEquals(
            SetupResult.UNAUTHORIZED,
            debugging.classifyConnectionFailure(IOException("permission denied")),
        )
        assertEquals(
            SetupResult.CONNECT_FAILED,
            debugging.classifyConnectionFailure(IOException("connection refused")),
        )
    }

    @Test
    fun expiredPairingIsDistinctFromPairRejection() {
        assertEquals(
            SetupResult.PAIRING_EXPIRED,
            debugging.classifyConnectionFailure(IOException("pairing code expired")),
        )
        assertEquals(
            SetupResult.PAIRING_EXPIRED,
            debugging.classifyConnectionFailure(IOException("pair invalid")),
        )
    }
}
