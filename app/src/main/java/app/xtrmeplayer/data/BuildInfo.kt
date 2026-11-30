package app.xtrmeplayer.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/** Which build is installed and which key signed it. Android refuses to update an app signed with a different key. */
object BuildInfo {
    fun describe(context: Context): String = try {
        val pm = context.packageManager
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        val signatures = if (modern) info.signingInfo?.apkContentsSigners else info.signatures
        @Suppress("DEPRECATION")
        val code = if (modern) info.longVersionCode else info.versionCode.toLong()
        val key = signatures?.firstOrNull()?.let { fingerprint(it.toByteArray()) } ?: "unknown"
        "Version ${info.versionName} (build $code)  ·  signing key $key"
    } catch (e: Exception) {
        "Version unknown"
    }

    /** The first 8 bytes of the certificate's SHA-256, written the way `keytool -list -v` writes it. */
    fun fingerprint(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificate).take(8).joinToString(":") { "%02X".format(it) }
}
