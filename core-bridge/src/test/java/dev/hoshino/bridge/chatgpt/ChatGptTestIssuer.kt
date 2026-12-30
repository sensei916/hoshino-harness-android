// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.chatgpt

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

abstract class ChatGptTestIssuer {
    protected lateinit var server: MockWebServer
    protected lateinit var auth: ChatGptOAuth
    protected val keys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    protected var clock = 1_800_000_000_000L
    protected val issuer get() = server.url("/").toString().trimEnd('/')

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        auth = ChatGptOAuth(OkHttpClient(), issuer, now = { clock })
    }

    @After fun tearDown() { server.shutdown() }

    protected fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    protected fun jwt(claims: String, kid: String = "k1", key: KeyPair = keys, alg: String = "RS256"): String {
        val head = b64("""{"alg":"$alg","kid":"$kid","typ":"JWT"}""".toByteArray())
        val body = b64(claims.toByteArray())
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(key.private); update("$head.$body".toByteArray()); sign() }
        return "$head.$body.${b64(sig)}"
    }

    protected fun jwks(kid: String = "k1"): MockResponse {
        val pub = keys.public as RSAPublicKey
        fun unsigned(b: java.math.BigInteger) = b.toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        return MockResponse().setBody("""{"keys":[{"kty":"RSA","kid":"$kid","alg":"RS256","n":"${b64(unsigned(pub.modulus))}","e":"${b64(unsigned(pub.publicExponent))}"}]}""")
    }

    protected fun claims(aud: String = "client-1", nonce: String = "n", exp: Long = clock / 1000 + 3600, iss: String = issuer) =
        """{"iss":"$iss","aud":"$aud","sub":"user-1","email":"a@b.test","nonce":"$nonce","exp":$exp,"iat":${clock / 1000}}"""

    protected fun query(url: String): Map<String, String> = url.toHttpUrl().let { u -> u.queryParameterNames.associateWith { u.queryParameter(it)!! } }
}
