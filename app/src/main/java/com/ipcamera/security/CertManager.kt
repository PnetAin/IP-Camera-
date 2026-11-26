package com.ipcamera.security

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/**
 * Generates and persists a self-signed ECDSA P-256 certificate for the HTTPS server.
 * The cert's SANs list the tablet's current LAN IPs; it is regenerated if they change
 * or the cert nears expiry. The user verifies [fingerprint] once in the browser.
 */
class CertManager(private val dir: File, private val store: CredentialStore) {

    private val file = File(dir, "server.p12")
    private val alias = "camera"

    fun sslFactory(): SSLServerSocketFactory {
        val ks = loadOrCreate()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, store.keystorePassword())
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
            .serverSocketFactory
    }

    fun fingerprint(): String {
        val cert = loadOrCreate().getCertificate(alias) as X509Certificate
        return MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString(":") { "%02X".format(it) }
    }

    private fun loadOrCreate(): KeyStore {
        val ips = localIpv4Addresses()
        val ipsKey = ips.sorted().joinToString(",")
        if (file.exists()) {
            runCatching {
                val ks = KeyStore.getInstance("PKCS12")
                file.inputStream().use { ks.load(it, store.keystorePassword()) }
                val cert = ks.getCertificate(alias) as X509Certificate
                val fresh = cert.notAfter.time - System.currentTimeMillis() > 30L * 24 * 3600 * 1000
                if (fresh && store.getString(PREF_IPS) == ipsKey) return ks
            }
        }
        return generate(ips, ipsKey)
    }

    private fun generate(ips: List<String>, ipsKey: String): KeyStore {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val name = X500Name("CN=IP Camera")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            name, BigInteger(64, SecureRandom()),
            Date(now - 60_000), Date(now + 397L * 24 * 3600 * 1000), name, kp.public
        )
        val sans = buildList {
            add(GeneralName(GeneralName.dNSName, "localhost"))
            ips.forEach { add(GeneralName(GeneralName.iPAddress, it)) }
        }
        builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(sans.toTypedArray()))
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))

        val signer = JcaContentSignerBuilder("SHA256withECDSA").setProvider(BouncyCastleProvider()).build(kp.private)
        val cert = JcaX509CertificateConverter().setProvider(BouncyCastleProvider()).getCertificate(builder.build(signer))

        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry(alias, kp.private, store.keystorePassword(), arrayOf(cert))
        dir.mkdirs()
        file.outputStream().use { ks.store(it, store.keystorePassword()) }
        store.putString(PREF_IPS, ipsKey)
        return ks
    }

    companion object {
        private const val PREF_IPS = "cert_ips"

        fun localIpv4Addresses(): List<String> =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress!! }
    }
}
