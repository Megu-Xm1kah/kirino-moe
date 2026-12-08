package ai.antigem.data.netcap

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.security.KeyChain
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Network Interceptor CA: one per install, made by the engine. The private key is kept encrypted with an Android
 * Keystore key (only this app can open it) and handed to the engine at each start; it is never written in plain text.
 * With root the certificate is installed as a system certificate until the next reboot.
 */
object NetcapCert {
    private const val ALIAS = "antigem_netcap_ca"

    /**
     * Shell helpers for the APEX store, one call per process but one action per mount namespace: unbind removes our
     * binds (they can stack), rebind = unbind + one fresh bind of the tmpfs store.
     */
    private val NS_FUNCS = """
SEEN=" "
BOUND=0
UNBOUND=0
ns_new() { NS=${'$'}(readlink /proc/${'$'}1/ns/mnt 2>/dev/null) || return 1; case "${'$'}SEEN" in *" ${'$'}NS "*) return 1 ;; esac; SEEN="${'$'}SEEN${'$'}NS "; return 0; }
ns_unbind() { i=0; while [ ${'$'}i -lt 400 ] && nsenter --mount=/proc/${'$'}1/ns/mnt -- /system/bin/umount /apex/com.android.conscrypt/cacerts 2>/dev/null; do i=${'$'}((i+1)); done; }
unbind() { ns_new ${'$'}1 && { ns_unbind ${'$'}1; UNBOUND=${'$'}((UNBOUND+1)); }; return 0; }
rebind() { ns_new ${'$'}1 || return 0; ns_unbind ${'$'}1; nsenter --mount=/proc/${'$'}1/ns/mnt -- /system/bin/mount --bind /system/etc/security/cacerts /apex/com.android.conscrypt/cacerts 2>/dev/null && BOUND=${'$'}((BOUND+1)) || true; }
""".trim()
    private const val PREFS = "netcap_prefs"

    private fun dir(c: Context) = File(c.filesDir, "netcap_ca").apply { mkdirs() }

    fun certPem(c: Context): String? = File(dir(c), "ca.crt").takeIf { it.exists() }?.readText()

    /** (certificate PEM, key PEM) or null when there is none yet. */
    fun load(c: Context): Pair<String, String>? = runCatching {
        val crt = File(dir(c), "ca.crt")
        val enc = File(dir(c), "ca.key.enc")
        if (!crt.exists() || !enc.exists()) return null
        val bytes = enc.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        crt.readText() to String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun save(c: Context, certPem: String, keyPem: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(keyPem.toByteArray(Charsets.UTF_8))
        File(dir(c), "ca.key.enc").writeBytes(out)
        File(dir(c), "ca.crt").writeText(certPem)
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    private fun x509(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate

    /** Android's file name for a CA: OpenSSL's old subject hash (MD5 of the DER subject, first 4 bytes little-endian). */
    fun androidName(pem: String): String {
        val md5 = MessageDigest.getInstance("MD5").digest(x509(pem).subjectX500Principal.encoded)
        val v = (md5[0].toLong() and 0xff) or ((md5[1].toLong() and 0xff) shl 8) or ((md5[2].toLong() and 0xff) shl 16) or ((md5[3].toLong() and 0xff) shl 24)
        return String.format("%08x.0", v)
    }

    /** Whether this app sees the CA in the system store (apps started after an install see it too). */
    fun isTrusted(c: Context): Boolean {
        val pem = certPem(c) ?: return false
        val name = androidName(pem)
        return File("/apex/com.android.conscrypt/cacerts/$name").exists() || File("/system/etc/security/cacerts/$name").exists()
    }

    /** Where the phone trusts the certificate. */
    enum class Trust {
        /** The engine has not made one yet (it does at its first start). */
        NO_CERT,
        /** A system certificate that this app sees: every app started since trusts it. */
        SYSTEM,
        /** Installed with root this boot, but this app's view doesn't show it (apps started since still trust it). */
        ROOT_THIS_BOOT,
        /** Installed by hand as a user certificate: only apps that allow user certificates trust it. */
        USER,
        NONE
    }

    fun trust(c: Context): Trust {
        val pem = certPem(c) ?: return Trust.NO_CERT
        return when {
            isTrusted(c) -> Trust.SYSTEM
            // installed this boot but this app doesn't see it: only fine when this process is older than the install
            // (an older process keeps its view). Started after it and still not there = it is gone (another app's
            // install or Remove replaced the system list, or the mounts were undone): not installed.
            installedThisBoot(c) && android.os.Process.getStartElapsedRealtime() < installedAtElapsed(c) -> Trust.ROOT_THIS_BOOT
            userInstalled(pem) -> Trust.USER
            else -> Trust.NONE
        }
    }

    /** In Android's user certificates (Chrome, Brave, Edge… trust those, not added system ones). */
    fun inUserStore(c: Context): Boolean = certPem(c)?.let { userInstalled(it) } == true

    /** Android's CA store lists user certificates as "user:<name>": is ours one of them? */
    private fun userInstalled(pem: String): Boolean = runCatching {
        val want = x509(pem)
        val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        ks.aliases().toList().any { it.startsWith("user:") && ks.getCertificate(it) == want }
    }.getOrDefault(false)

    private fun bootTime() = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    /** When (elapsedRealtime) the last root install of this boot was done; 0 = unknown. */
    private fun installedAtElapsed(c: Context): Long =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("cert_at_elapsed", Long.MAX_VALUE)

    private fun installedThisBoot(c: Context): Boolean {
        val at = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("cert_boot", 0L)
        return at != 0L && kotlin.math.abs(at - bootTime()) < 60_000
    }

    /** For agents (net_cert status). */
    fun statusText(c: Context): String = when (trust(c)) {
        Trust.NO_CERT -> "no certificate yet (the engine makes one at its first start)"
        Trust.SYSTEM -> "system certificate ✓ (until reboot; restart the app under test after installing)"
        Trust.ROOT_THIS_BOOT -> "installed with root this boot (apps started since then trust it)"
        Trust.USER -> "installed by the user as a user certificate: only apps that allow user certificates (debug builds, Chrome) " +
            "trust it; for other apps install it with root: net_cert action=install"
        Trust.NONE -> "not installed: net_cert action=install (root), or the user installs it as a user certificate (only apps that allow user certificates, like debug builds, then work)"
    }

    const val FILE_NAME = "antigem-network-interceptor-ca.crt"

    /**
     * Writes the certificate to Downloads (for an install by hand, or other tools) and returns where it went. Android
     * 10+ through MediaStore (no storage permission needed; an older copy this app made is replaced).
     */
    suspend fun saveToDownloads(c: Context): Pair<String, Uri?> = withContext(Dispatchers.IO) {
        val pem = certPem(c) ?: throw IOException("no certificate yet: start the engine once")
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = c.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // the older copy we made (other apps' files of that name aren't visible to us, so never touched)
            runCatching {
                resolver.delete(collection, "${MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(FILE_NAME))
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(collection, values) ?: throw IOException("Android did not let the app create the file")
            resolver.openOutputStream(uri)?.use { it.write(pem.toByteArray()) } ?: throw IOException("could not write the file")
            "${Environment.DIRECTORY_DOWNLOADS}/$FILE_NAME" to uri
        } else {
            @Suppress("DEPRECATION")
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            val f = File(dl, FILE_NAME)
            f.writeText(pem)
            f.absolutePath to null
        }
    }

    /** The certificate as a file in the app's cache, for sharing (.crt PEM). */
    fun shareFile(c: Context): File {
        val pem = certPem(c) ?: throw IOException("no certificate yet: start the engine once")
        val dir = File(c.cacheDir, "netcap_share").apply { mkdirs() }
        return File(dir, FILE_NAME).apply { writeText(pem) }
    }

    /**
     * Android 7–10: the system's own "install a certificate" screen, filled with ours (the user names it and confirms).
     * Android 11+ refuses CA certificates from apps: null then (the user installs the saved file in Settings).
     */
    fun installIntent(c: Context): Intent? {
        if (Build.VERSION.SDK_INT >= 30) return null
        val pem = certPem(c) ?: return null
        return KeyChain.createInstallIntent()
            .putExtra(KeyChain.EXTRA_CERTIFICATE, x509(pem).encoded)
            .putExtra(KeyChain.EXTRA_NAME, "AntiGem Network Interceptor")
    }

    /** Opens the first of [actions] the phone has (Settings pages differ between phones). */
    private fun openFirst(c: Context, vararg actions: String): Boolean {
        for (a in actions) {
            val i = Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (i.resolveActivity(c.packageManager) == null) continue
            if (runCatching { c.startActivity(i) }.isSuccess) return true
        }
        return false
    }

    /** Settings → Security (where "Encryption & credentials → Install a certificate" is). */
    fun openSecuritySettings(c: Context): Boolean =
        openFirst(c, android.provider.Settings.ACTION_SECURITY_SETTINGS, android.provider.Settings.ACTION_SETTINGS)

    /** Settings → Trusted credentials → User (to remove a user certificate). */
    fun openTrustedCredentials(c: Context): Boolean =
        openFirst(c, "com.android.settings.TRUSTED_CREDENTIALS_USER", "com.android.settings.TRUSTED_CREDENTIALS",
            android.provider.Settings.ACTION_SECURITY_SETTINGS, android.provider.Settings.ACTION_SETTINGS)

    /** First line every root script prints: once it shows, the root prompt was answered. */
    internal const val GRANTED = "@@granted"

    private fun installScriptFor(name: String, pem: String): String = """
        set -e
        echo $GRANTED
        echo "Root access granted"
        NAME=$name
        TMP=/data/local/tmp/antigem-netcap-ca
        rm -rf "${'$'}TMP"; mkdir -p -m 700 "${'$'}TMP"
        cat > "${'$'}TMP/${'$'}NAME" <<'ANTIGEM_CA_EOF'
        __PEM__
        ANTIGEM_CA_EOF
        if [ -d /apex/com.android.conscrypt/cacerts ]; then SRC=/apex/com.android.conscrypt/cacerts; else SRC=/system/etc/security/cacerts; fi
        N=0
        for f in "${'$'}SRC"/*; do [ "${'$'}(basename "${'$'}f")" = "${'$'}NAME" ] || { cp "${'$'}f" "${'$'}TMP"/ 2>/dev/null && N=${'$'}((N+1)); } || true; done
        echo "Copied the phone's ${'$'}N system certificates and added Kirino's (${'$'}NAME)"
        umount /system/etc/security/cacerts 2>/dev/null || true
        mount -t tmpfs tmpfs /system/etc/security/cacerts
        echo "Mounted a temporary folder (in memory) over /system/etc/security/cacerts"
        cp "${'$'}TMP"/* /system/etc/security/cacerts/
        chown root:root /system/etc/security/cacerts/*
        chmod 644 /system/etc/security/cacerts/*
        chcon u:object_r:system_file:s0 /system/etc/security/cacerts 2>/dev/null || true
        chcon u:object_r:system_file:s0 /system/etc/security/cacerts/* 2>/dev/null || true
        echo "Copied the certificates in, set owner, permissions and SELinux label"
        if [ -d /apex/com.android.conscrypt/cacerts ]; then
          # Android 14+: the store is in the Conscrypt APEX; bind ours over it in zygote's and every app's mount
          # namespace, once per namespace (many apps share one), after removing older binds there. Android's own ps
          # (toybox) by full path: at boot the root manager runs this with BusyBox, whose ps has no -P
          echo "Android 14+: linking it into zygote and every running app (this can take a few seconds)"
          __NSFUNCS__
          for Z in ${'$'}(pidof zygote zygote64 2>/dev/null); do
            rebind ${'$'}Z
            for P in ${'$'}(/system/bin/ps -o PID -P ${'$'}Z 2>/dev/null | grep -v PID); do rebind ${'$'}P; done
          done
          echo "Linked into ${'$'}BOUND app groups (mount namespaces)"
        fi
        rm -rf "${'$'}TMP"
        ls /system/etc/security/cacerts/${'$'}NAME >/dev/null
        echo "Done: the certificate is a system certificate until the next reboot"
        echo installed
    """.trimIndent().replace("__NSFUNCS__", NS_FUNCS).replace("__PEM__", pem.trim())

    private val REMOVE_SCRIPT get() = """
        echo $GRANTED
        echo "Root access granted"
        if [ -d /apex/com.android.conscrypt/cacerts ]; then
          echo "Android 14+: removing the links from zygote and every running app"
          __NSFUNCS__
          for Z in ${'$'}(pidof zygote zygote64 2>/dev/null); do
            unbind ${'$'}Z
            for P in ${'$'}(/system/bin/ps -o PID -P ${'$'}Z 2>/dev/null | grep -v PID); do unbind ${'$'}P; done
          done
          echo "Unlinked from ${'$'}UNBOUND app groups"
        fi
        umount /system/etc/security/cacerts 2>/dev/null && echo "Removed the temporary certificate folder" || echo "No temporary certificate folder was mounted"
        echo "Done (apps already running keep it until they restart; a reboot removes it everywhere)"
        echo removed
    """.trimIndent().replace("__NSFUNCS__", NS_FUNCS)

    /** The exact commands the root install runs (shown before it runs; the certificate itself shortened). */
    fun installScriptPreview(c: Context): String? {
        val pem = certPem(c) ?: return null
        val shortPem = "-----BEGIN CERTIFICATE-----\n(Kirino's certificate, ${pem.trim().lines().size} lines)\n-----END CERTIFICATE-----"
        return "# su --mount-master -c \"sh netcap-root.sh\"   (or: su -c \"nsenter --mount=/proc/1/ns/mnt -- sh netcap-root.sh\")\n\n" +
            installScriptFor(androidName(pem), shortPem)
    }

    fun removeScriptPreview(): String = "# su --mount-master -c \"sh netcap-root.sh\"\n\n$REMOVE_SCRIPT"

    /**
     * Installs the CA as a system certificate with root, until the next reboot. [log] gets each step as it happens (on
     * the main thread). Cancelling the coroutine stops the script.
     */
    suspend fun install(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pem = certPem(c) ?: throw IOException("no certificate yet: start the engine once")
            val name = androidName(pem)
            val (code, out) = runRoot(c, installScriptFor(name, pem), log)
            if (code != 0 || out.lines().none { it.trim() == "installed" }) throw IOException(rootFailure(code, out))
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("cert_boot", bootTime())
                .putLong("cert_at_elapsed", SystemClock.elapsedRealtime()).apply()
            // hosts whose app refused the certificate before were passed through without decrypting: try them again
            runCatching { if (NetcapManager.isRunning) NetcapApi.tool("net_capture", org.json.JSONObject().put("action", "reset_untrusted")) }
            "installed as system certificate $name until reboot; restart the apps you capture so they use it"
        }
    }

    /** Removes the system certificate mounts made by [install]. */
    suspend fun remove(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (code, out) = runRoot(c, REMOVE_SCRIPT, log)
            if (out.lines().none { it.trim() == "removed" }) throw IOException(rootFailure(code, out))
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("cert_boot").apply()
            "removed (apps already running keep it until they restart; a reboot removes it everywhere)"
        }
    }

    // ---- the root module: the same install at every boot ----

    const val MODULE_ID = "antigem_netcap_ca"

    /** A module was installed from here (the module itself lives in /data/adb, which only root can read). */
    fun moduleInstalled(c: Context): Boolean =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("module_installed", false)

    /**
     * A Magisk-format module (KernelSU and APatch take the same zip): the certificate in its system/ folder (the root
     * manager overlays it on /system: enough up to Android 13); post-fs-data.sh binds a copy of the Conscrypt APEX store
     * with it over the store before zygote starts (Android 14+); service.sh runs the full "Install with root" after the
     * boot only when that didn't take.
     */
    private fun buildModule(c: Context, name: String, pem: String): File {
        val zip = File(c.cacheDir, "netcap-module.zip")
        val updateBinary = """
            #!/sbin/sh
            umask 022
            ui_print() { echo "${'$'}1"; }
            OUTFD=${'$'}2
            ZIPFILE=${'$'}3
            mount /data 2>/dev/null
            [ -f /data/adb/magisk/util_functions.sh ] || { ui_print "Magisk v20.4+ is needed"; exit 1; }
            . /data/adb/magisk/util_functions.sh
            install_module
            exit 0
        """.trimIndent() + "\n"
        val prop = """
            id=$MODULE_ID
            name=AntiGem Network Interceptor CA
            version=$name
            versionCode=1
            author=AntiGem
            description=Trusts AntiGem's Network Interceptor certificate ($name) as a system certificate after every boot. Remove it in your root manager or in AntiGem (Settings > Network Interceptor > Certificate).
        """.trimIndent() + "\n"
        // Early, before zygote starts (like ProxyPin's module): Android 14+ reads the Conscrypt APEX store, so bind a
        // copy of it with our certificate over it in init's view; zygote and every app started later inherit it.
        // (Android 13 and older: Magisk's own mount of the module's system/ folder is enough.)
        val postFs = """
            #!/system/bin/sh
            MODDIR=${'$'}{0%/*}
            exec > "${'$'}MODDIR/post-fs-data.log" 2>&1
            A=/apex/com.android.conscrypt/cacerts
            [ -d "${'$'}A" ] || { echo "no APEX store: the system/ overlay does it"; exit 0; }
            T=/data/local/tmp/antigem-cacerts
            umount "${'$'}T" 2>/dev/null; rm -rf "${'$'}T"; mkdir -p -m 700 "${'$'}T"
            mount -t tmpfs tmpfs "${'$'}T"
            cp -f "${'$'}A"/* "${'$'}T"/
            cp -f "${'$'}MODDIR"/system/etc/security/cacerts/*.0 "${'$'}T"/
            chown -R 0:0 "${'$'}T"; chmod 644 "${'$'}T"/*
            CTX=${'$'}(ls -Zd "${'$'}A" | awk '{print ${'$'}1}')
            chcon -R "${'$'}{CTX:-u:object_r:system_file:s0}" "${'$'}T"
            [ "${'$'}(ls -1 "${'$'}T" | wc -l)" -gt 10 ] || { echo "copy failed"; exit 0; }
            mount -o bind "${'$'}T" "${'$'}A"
            for P in ${'$'}(/system/bin/pidof zygote zygote64 2>/dev/null); do nsenter --mount=/proc/${'$'}P/ns/mnt -- /system/bin/mount --bind "${'$'}T" "${'$'}A"; done
            echo "bound $name over the APEX store"
        """.trimIndent() + "\n"
        // Backup after the boot: when the early step didn't take (zygote's view lacks the certificate), the full install
        val service = """
            #!/system/bin/sh
            MODDIR=${'$'}{0%/*}
            until [ "${'$'}(getprop sys.boot_completed)" = "1" ]; do sleep 2; done
            sleep 3
            Z=${'$'}(/system/bin/pidof zygote64 zygote 2>/dev/null | awk '{print ${'$'}1}')
            if [ -n "${'$'}Z" ] && nsenter --mount=/proc/${'$'}Z/ns/mnt -- ls /apex/com.android.conscrypt/cacerts/$name >/dev/null 2>&1; then
              echo "already trusted (early step)" > "${'$'}MODDIR/last-run.log"
            elif [ -d /apex/com.android.conscrypt/cacerts ]; then
              sh "${'$'}MODDIR/install-ca.sh" > "${'$'}MODDIR/last-run.log" 2>&1
            fi
        """.trimIndent() + "\n"
        java.util.zip.ZipOutputStream(zip.outputStream()).use { z ->
            fun put(path: String, text: String) {
                z.putNextEntry(java.util.zip.ZipEntry(path)); z.write(text.toByteArray()); z.closeEntry()
            }
            put("META-INF/com/google/android/update-binary", updateBinary)
            put("META-INF/com/google/android/updater-script", "#MAGISK\n")
            put("module.prop", prop)
            put("post-fs-data.sh", postFs)
            put("service.sh", service)
            put("install-ca.sh", installScriptFor(name, pem) + "\n")
            put("system/etc/security/cacerts/$name", pem.trim() + "\n")
        }
        zip.setReadable(true, false)
        return zip
    }

    /** Installs the module with the root manager there is (Magisk, KernelSU or APatch); active after a reboot. */
    suspend fun installModule(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pem = certPem(c) ?: throw IOException("no certificate yet: start the engine once")
            val name = androidName(pem)
            val zip = buildModule(c, name, pem)
            try {
                val script = """
                    echo $GRANTED
                    echo "Root access granted"
                    Z=/data/local/tmp/antigem-netcap-module.zip
                    cp "${zip.absolutePath}" "${'$'}Z" && chmod 644 "${'$'}Z"
                    if command -v magisk >/dev/null 2>&1; then
                      echo "Installing the module with Magisk"
                      magisk --install-module "${'$'}Z"
                    elif [ -x /data/adb/ksud ]; then
                      echo "Installing the module with KernelSU"
                      /data/adb/ksud module install "${'$'}Z"
                    elif [ -x /data/adb/apd ]; then
                      echo "Installing the module with APatch"
                      /data/adb/apd module install "${'$'}Z"
                    else
                      echo "No Magisk, KernelSU or APatch found"
                      rm -f "${'$'}Z"; exit 3
                    fi
                    R=${'$'}?
                    rm -f "${'$'}Z"
                    [ ${'$'}R -eq 0 ] && [ -d /data/adb/modules_update/$MODULE_ID -o -d /data/adb/modules/$MODULE_ID ] && echo module_installed
                """.trimIndent()
                val (code, out) = runRoot(c, script, log, marker = "module_installed")
                if (out.lines().none { it.trim() == "module_installed" }) throw IOException(rootFailure(code, out))
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("module_installed", true).apply()
                // the root manager starts the module at the next boot; for this boot, do the same install now (no reboot)
                if (trust(c) != Trust.SYSTEM) {
                    log("The module starts with the next boot; installing it for this boot now too…")
                    install(c, log).getOrElse { throw IOException("the module is installed, but installing for this boot failed: ${it.message}") }
                }
                "module installed: the certificate is a system certificate now and after every boot"
            } finally {
                zip.delete()
            }
        }
    }

    /** Marks the module for removal (gone after the next reboot; the certificate stays until then). */
    suspend fun removeModule(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val script = """
                echo $GRANTED
                echo "Root access granted"
                if [ -x /data/adb/ksud ] && ! command -v magisk >/dev/null 2>&1; then
                  /data/adb/ksud module uninstall $MODULE_ID 2>&1 || true
                fi
                rm -rf /data/adb/modules_update/$MODULE_ID
                if [ -d /data/adb/modules/$MODULE_ID ]; then
                  touch /data/adb/modules/$MODULE_ID/remove
                  echo "The module is removed at the next reboot"
                else
                  echo "No module was installed"
                fi
                echo module_removed
            """.trimIndent()
            val (code, out) = runRoot(c, script, log, marker = "module_removed")
            if (out.lines().none { it.trim() == "module_removed" }) throw IOException(rootFailure(code, out))
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("module_installed", false).apply()
            "the module is removed at the next reboot"
        }
    }

    // ---- browsers: Android's user certificates ----

    /**
     * Chromium browsers (Chrome, Brave, Edge, Samsung Internet…) keep their own root list and, on top of it, trust
     * Android's *user* certificates, not certificates added to the system store. With root the certificate goes straight
     * into the user store (/data/misc/user/0/cacerts-added, owner system, label misc_user_data_file) instead of the
     * Settings steps; it stays after reboots. Pinned browsers/sites and Firefox still refuse it.
     */
    suspend fun installForBrowsers(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pem = certPem(c) ?: throw IOException("no certificate yet: start the engine once")
            val name = androidName(pem)
            val script = """
                set -e
                echo $GRANTED
                echo "Root access granted"
                D=/data/misc/user/0/cacerts-added
                mkdir -p "${'$'}D"
                chown system:system "${'$'}D"; chmod 755 "${'$'}D"
                cat > "${'$'}D/$name" <<'ANTIGEM_CA_EOF'
                __PEM__
                ANTIGEM_CA_EOF
                chown system:system "${'$'}D/$name"; chmod 644 "${'$'}D/$name"
                chcon -R u:object_r:misc_user_data_file:s0 "${'$'}D" 2>/dev/null || true
                echo "Added it to Android's user certificates ($name): browsers that trust those see it after they restart"
                echo browsers_installed
            """.trimIndent().replace("__PEM__", pem.trim())
            val (code, out) = runRoot(c, script, log, marker = "browsers_installed")
            if (out.lines().none { it.trim() == "browsers_installed" }) throw IOException(rootFailure(code, out))
            runCatching { if (NetcapManager.isRunning) NetcapApi.tool("net_capture", org.json.JSONObject().put("action", "reset_untrusted")) }
            "added for browsers; close and reopen the browser so it reads it"
        }
    }

    suspend fun removeForBrowsers(c: Context, log: (String) -> Unit = {}): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val pem = certPem(c) ?: throw IOException("no certificate yet")
            val name = androidName(pem)
            val script = """
                echo $GRANTED
                echo "Root access granted"
                F=/data/misc/user/0/cacerts-added/$name
                if [ -f "${'$'}F" ]; then rm -f "${'$'}F" && echo "Removed it from Android's user certificates"; else echo "It wasn't in the user certificates"; fi
                echo browsers_removed
            """.trimIndent()
            val (code, out) = runRoot(c, script, log, marker = "browsers_removed")
            if (out.lines().none { it.trim() == "browsers_removed" }) throw IOException(rootFailure(code, out))
            "removed for browsers (a browser that is open keeps it until it restarts)"
        }
    }

    internal fun rootFailure(code: Int, out: String): String = when (code) {
        CODE_NO_SU -> "su was not found: this phone is not rooted, or the root manager hides su from Kirino"
        CODE_NO_ANSWER -> "no answer from root in ${PROMPT_TIMEOUT_S} s: the root prompt was not answered, or root was denied for Kirino"
        CODE_TIMEOUT -> "the root script did not finish in ${TOTAL_TIMEOUT_S} s"
        else -> "root failed (exit $code): ${out.lines().filter { !it.startsWith("@@") }.joinToString("\n").takeLast(600)}"
    }

    private const val CODE_NO_SU = -1
    private const val CODE_NO_ANSWER = 125
    private const val CODE_TIMEOUT = 124
    private const val PROMPT_TIMEOUT_S = 30
    private const val TOTAL_TIMEOUT_S = 120

    /**
     * Runs a script as root in the global mount namespace (so other apps see the mounts): `su --mount-master`
     * (Magisk, KernelSU, APatch), or else plain su entering init's namespace with nsenter. [fileName]: the script's
     * file in the cache folder (root capture uses its own, so it never overwrites a certificate script that runs).
     */
    internal suspend fun runRoot(c: Context, script: String, log: (String) -> Unit, marker: String? = null,
                                 fileName: String = "netcap-root.sh"): Pair<Int, String> {
        val file = File(c.cacheDir, fileName)
        file.writeText(script + "\n")
        file.setReadable(true, false)
        val main = Handler(Looper.getMainLooper())
        val say: (String) -> Unit = { line -> main.post { log(line) } }
        try {
            say("Asking for root (answer the root prompt if one shows)…")
            val first = exec(listOf("su", "--mount-master", "-c", "sh ${file.absolutePath}"), say, marker)
            val unsupported = first.first != 0 && !first.second.contains(GRANTED) &&
                Regex("(?i)(invalid|unknown|unrecognized) option|usage:").containsMatchIn(first.second)
            if (!unsupported) return first
            say("This su has no --mount-master: entering init's mount namespace with nsenter instead…")
            return exec(listOf("su", "-c", "nsenter --mount=/proc/1/ns/mnt -- sh ${file.absolutePath}"), say, marker)
        } finally {
            file.delete()
        }
    }

    /** Runs [cmd], passing each output line to [say]; stops it on cancel, without a root answer, or when too slow. */
    private suspend fun exec(cmd: List<String>, say: (String) -> Unit, marker: String? = null): Pair<Int, String> {
        val p = try {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        } catch (e: IOException) {
            return CODE_NO_SU to ""
        }
        val out = StringBuffer()
        val granted = java.util.concurrent.atomic.AtomicBoolean(false)
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    out.append(line).append('\n')
                    if (line.trim() == GRANTED) granted.set(true)
                    else if (line.isNotBlank() && line.trim() !in setOf("installed", "removed", marker)) say(line)
                }
            }
        }.apply { isDaemon = true; start() }
        val start = System.currentTimeMillis()
        try {
            while (true) {
                try {
                    val code = p.exitValue()
                    reader.join(2000)
                    return code to out.toString()
                } catch (_: IllegalThreadStateException) {
                    val waited = System.currentTimeMillis() - start
                    if (!granted.get() && waited > TimeUnit.SECONDS.toMillis(PROMPT_TIMEOUT_S.toLong())) {
                        p.destroy()
                        return CODE_NO_ANSWER to out.toString()
                    }
                    if (waited > TimeUnit.SECONDS.toMillis(TOTAL_TIMEOUT_S.toLong())) {
                        p.destroy()
                        return CODE_TIMEOUT to out.toString()
                    }
                    delay(100) // cancellable: Cancel in the settings page lands here
                }
            }
        } finally {
            runCatching { p.exitValue() }.onFailure { p.destroy() }
        }
    }
}

/**
 * The settings page's root install / remove: runs on its own (leaving the page doesn't stop it) and keeps its log, so
 * the page shows each step live and still shows the result when opened again.
 */
object NetcapCertTask {
    data class State(
        val running: Boolean = false,
        /** What runs: install, remove, module_install, module_remove, browsers_install, browsers_remove. */
        val action: String = "install",
        val lines: List<String> = emptyList(),
        /** null while running or before the first run. */
        val ok: Boolean? = null,
        val message: String? = null
    )

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(State())
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    private var job: kotlinx.coroutines.Job? = null

    private fun add(line: String) {
        _state.value = _state.value.let { it.copy(lines = (it.lines + line).takeLast(200)) }
    }

    fun install(c: Context) = run(c, "install")
    fun remove(c: Context) = run(c, "remove")
    fun installModule(c: Context) = run(c, "module_install")
    fun removeModule(c: Context) = run(c, "module_remove")
    fun installForBrowsers(c: Context) = run(c, "browsers_install")
    fun removeForBrowsers(c: Context) = run(c, "browsers_remove")

    private fun run(c: Context, action: String) {
        if (job?.isActive == true) return
        val app = c.applicationContext
        _state.value = State(running = true, action = action)
        job = scope.launch {
            val r = when (action) {
                "install" -> NetcapCert.install(app, ::add)
                "remove" -> NetcapCert.remove(app, ::add)
                "module_install" -> NetcapCert.installModule(app, ::add)
                "browsers_install" -> NetcapCert.installForBrowsers(app, ::add)
                "browsers_remove" -> NetcapCert.removeForBrowsers(app, ::add)
                else -> NetcapCert.removeModule(app, ::add)
            }
            _state.value = _state.value.copy(running = false, ok = r.isSuccess, message = r.getOrNull() ?: r.exceptionOrNull()?.message)
        }
    }

    /** Stops the script (it was waiting for the root prompt, or is still running). */
    fun cancel(stoppedText: String) {
        val j = job ?: return
        if (!j.isActive) return
        j.cancel()
        _state.value = _state.value.copy(running = false, ok = false, message = stoppedText)
    }
}
