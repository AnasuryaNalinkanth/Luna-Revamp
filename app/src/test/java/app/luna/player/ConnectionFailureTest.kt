package app.luna.player

import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.StreamResolveException.Reason
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class ConnectionFailureTest {
    private fun wrapped(cause: Exception) = RuntimeException(IOException(cause.message, cause))

    @Test
    fun onlySilenceCountsAsTheConnection() {
        assertTrue(isConnectionFailure(wrapped(StreamResolveException(Reason.NETWORK, "", null, null))))
        assertTrue(isConnectionFailure(wrapped(UnknownHostException())))
        assertFalse(isConnectionFailure(wrapped(StreamResolveException(Reason.UNAVAILABLE, "", null, null))))
        assertFalse(isConnectionFailure(wrapped(IOException("YouTube returned no playable stream"))))
    }
}
