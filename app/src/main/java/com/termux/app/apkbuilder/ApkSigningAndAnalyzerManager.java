package com.termux.app.apkbuilder;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipFile;

/**
 * Isolated APK Signing Manager & Real APK/AAB Analyzer.
 */
public final class ApkSigningAndAnalyzerManager {

    private final Context mContext;
    private final ApkBuilderDatabaseHelper mDb;
    private final File mPrivateKeysRoot;
    private final File mArtifactsRoot;

    public ApkSigningAndAnalyzerManager(@NonNull Context context) {
        this(context, ApkBuilderDatabaseHelper.getInstance(context),
            new File(context.getFilesDir(), "apkbuilder_private_keys"),
            new File(context.getFilesDir(), "apkbuilder_artifacts"));
    }

    public ApkSigningAndAnalyzerManager(@NonNull Context context, @NonNull ApkBuilderDatabaseHelper db,
                                        @NonNull File privateKeysRoot, @NonNull File artifactsRoot) {
        this.mContext = context.getApplicationContext();
        this.mDb = db;
        this.mPrivateKeysRoot = privateKeysRoot;
        this.mArtifactsRoot = artifactsRoot;
        if (!mPrivateKeysRoot.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mPrivateKeysRoot.mkdirs();
        }
        if (!mArtifactsRoot.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mArtifactsRoot.mkdirs();
        }
    }

    @NonNull
    public File getArtifactsRoot() {
        return mArtifactsRoot;
    }

    /**
     * Sanitizes a user-supplied APK/AAB filename, strips path traversal characters, and
     * ensures the required .apk or .aab extension is preserved.
     */
    @NonNull
    public static String sanitizeArtifactFileName(@NonNull String rawName, @NonNull String artifactType) {
        String ext = "aab".equalsIgnoreCase(artifactType) ? ".aab" : ".apk";
        String trimmed = rawName.trim();
        // Take only the base segment if slashes were entered
        int lastSlash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        if (lastSlash >= 0) trimmed = trimmed.substring(lastSlash + 1);
        trimmed = trimmed.replace("..", "");
        // Strip existing matching extension before sanitizing base name
        if (trimmed.toLowerCase(Locale.US).endsWith(ext)) {
            trimmed = trimmed.substring(0, trimmed.length() - ext.length());
        } else if (trimmed.toLowerCase(Locale.US).endsWith(".apk") || trimmed.toLowerCase(Locale.US).endsWith(".aab")) {
            trimmed = trimmed.substring(0, trimmed.length() - 4);
        }
        String safeBase = trimmed.replaceAll("[^A-Za-z0-9._-]", "_").replaceAll("^[._-]+|[._-]+$", "");
        if (safeBase.isEmpty()) {
            throw new IllegalArgumentException("Please enter a valid filename (letters, numbers, -, _, .)");
        }
        if (safeBase.length() > 140) {
            safeBase = safeBase.substring(0, 140);
        }
        return safeBase + ext;
    }

    @NonNull
    public JSONObject renameArtifact(@NonNull String artifactId, @NonNull String ownerId,
                                     @NonNull String requestedName) throws Exception {
        JSONObject art = mDb.getArtifact(artifactId, ownerId);
        if (art == null) {
            throw new IOException("Artifact not found: " + artifactId);
        }
        String artType = art.optString("artifact_type", "apk");
        String safeFileName = sanitizeArtifactFileName(requestedName, artType);
        File currentFile = new File(art.optString("storage_location", ""));
        if (!currentFile.isFile()) {
            throw new IOException("Artifact file missing on disk: " + currentFile.getName());
        }
        String rootCanon = mArtifactsRoot.getCanonicalPath();
        String curCanon = currentFile.getCanonicalPath();
        if (!curCanon.startsWith(rootCanon + File.separator)) {
            throw new SecurityException("Refusing to rename file outside artifacts directory");
        }
        File targetFile = new File(currentFile.getParentFile(), safeFileName);
        if (!currentFile.getName().equals(safeFileName)) {
            if (targetFile.exists()) {
                throw new IOException("A file named '" + safeFileName + "' already exists");
            }
            if (!currentFile.renameTo(targetFile)) {
                try (FileInputStream fis = new FileInputStream(currentFile);
                     FileOutputStream fos = new FileOutputStream(targetFile)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
                    fos.flush();
                }
                //noinspection ResultOfMethodCallIgnored
                currentFile.delete();
            }
        }
        JSONObject meta = art.optJSONObject("metadata");
        if (meta == null) meta = new JSONObject();
        meta.put("file_name", safeFileName);
        mDb.updateArtifactLocationAndMetadata(artifactId, ownerId, targetFile.getAbsolutePath(), meta);
        JSONObject updated = mDb.getArtifact(artifactId, ownerId);
        return updated != null ? updated : art;
    }

    @NonNull
    public JSONObject deleteArtifact(@NonNull String artifactId, @NonNull String ownerId) throws Exception {
        JSONObject art = mDb.getArtifact(artifactId, ownerId);
        if (art == null) {
            throw new IOException("Artifact not found: " + artifactId);
        }
        long freedBytes = art.optLong("file_size", 0L);
        File f = new File(art.optString("storage_location", ""));
        String deletedName = f.getName();
        if (f.exists()) {
            String rootCanon = mArtifactsRoot.getCanonicalPath();
            String fileCanon = f.getCanonicalPath();
            if (fileCanon.startsWith(rootCanon + File.separator)) {
                freedBytes = Math.max(freedBytes, f.length());
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                // Clean up now-empty build artifact folder if safe
                File parent = f.getParentFile();
                if (parent != null && parent.isDirectory()
                        && parent.getCanonicalPath().startsWith(rootCanon + File.separator)) {
                    String[] remaining = parent.list();
                    if (remaining != null && remaining.length == 0) {
                        //noinspection ResultOfMethodCallIgnored
                        parent.delete();
                    }
                }
            }
        }
        boolean deleted = mDb.deleteArtifact(artifactId, ownerId);
        return new JSONObject()
            .put("ok", deleted)
            .put("deleted_id", artifactId)
            .put("deleted_file", deletedName)
            .put("freed_bytes", freedBytes);
    }

    @NonNull
    public JSONObject purgeAllArtifactsForOwner(@NonNull String ownerId,
                                                @Nullable Set<String> skipBuildJobIds) throws Exception {
        List<JSONObject> artifacts = mDb.listArtifacts(null, ownerId);
        int deletedCount = 0;
        long totalFreed = 0L;
        String rootCanon = mArtifactsRoot.getCanonicalPath();

        for (JSONObject art : artifacts) {
            String jobId = art.optString("build_job_id", "");
            if (skipBuildJobIds != null && !jobId.isEmpty() && skipBuildJobIds.contains(jobId)) {
                continue;
            }
            String artId = art.optString("id", "");
            long sz = art.optLong("file_size", 0L);
            File f = new File(art.optString("storage_location", ""));
            if (f.exists()) {
                try {
                    String fileCanon = f.getCanonicalPath();
                    if (fileCanon.startsWith(rootCanon + File.separator)) {
                        sz = Math.max(sz, f.length());
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        File parent = f.getParentFile();
                        if (parent != null && parent.isDirectory()
                                && parent.getCanonicalPath().startsWith(rootCanon + File.separator)) {
                            String[] rem = parent.list();
                            if (rem != null && rem.length == 0) {
                                //noinspection ResultOfMethodCallIgnored
                                parent.delete();
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (!artId.isEmpty() && mDb.deleteArtifact(artId, ownerId)) {
                deletedCount++;
                totalFreed += Math.max(0L, sz);
            }
        }

        return new JSONObject()
            .put("ok", true)
            .put("deleted_artifacts", deletedCount)
            .put("freed_bytes", totalFreed);
    }

    @NonNull
    public JSONObject generateKeystore(@NonNull String ownerId, @NonNull String projectId,
                                       @NonNull String keyAlias, @NonNull String storePassword,
                                       @NonNull String keyPassword, @NonNull String commonName,
                                       @NonNull String organization, int validityYears) throws Exception {
        if (storePassword.length() < 6 || keyPassword.length() < 6) {
            throw new IllegalArgumentException("Keystore and key passwords must be at least 6 characters");
        }
        File projectKeyDir = new File(mPrivateKeysRoot, sanitize(ownerId) + "/" + sanitize(projectId));
        if (!projectKeyDir.exists() && !projectKeyDir.mkdirs()) {
            throw new IOException("Cannot create isolated keystore directory");
        }
        String id = "ks_" + UUID.randomUUID().toString().substring(0, 10);
        File ksFile = new File(projectKeyDir, id + ".p12");
        String dname = "CN=" + sanitizeDn(commonName) + ", O=" + sanitizeDn(organization) + ", C=US";
        int days = Math.max(365, Math.min(validityYears, 50) * 365);

        String keytool = findToolBinary("keytool");
        ProcessBuilder pb = new ProcessBuilder(
            keytool, "-genkeypair", "-storetype", "PKCS12",
            "-keystore", ksFile.getAbsolutePath(), "-alias", keyAlias,
            "-keyalg", "RSA", "-keysize", "2048", "-validity", String.valueOf(days),
            "-dname", dname, "-storepass:env", "APKBUILDER_KS_PASS", "-keypass:env", "APKBUILDER_KEY_PASS"
        );
        pb.redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("APKBUILDER_KS_PASS", storePassword);
        env.put("APKBUILDER_KEY_PASS", keyPassword);
        Process p = pb.start();
        String output = readProcessOutput(p);
        int exit = p.waitFor();
        if (exit != 0 || !ksFile.isFile()) {
            throw new IOException("keytool failed (exit " + exit + "): " + redactSecrets(output, storePassword, keyPassword));
        }

        File credFile = new File(projectKeyDir, id + ".cred");
        JSONObject creds = new JSONObject();
        creds.put("store_pass", storePassword);
        creds.put("key_pass", keyPassword);
        GlobalResourceCacheManager.writeAtomicText(credFile, creds.toString());
        //noinspection ResultOfMethodCallIgnored
        credFile.setReadable(false, false);
        //noinspection ResultOfMethodCallIgnored
        credFile.setReadable(true, true);

        JSONObject certInfo = inspectKeystoreCertificate(ksFile, keyAlias, storePassword);
        JSONObject sc = new JSONObject();
        sc.put("id", id);
        sc.put("owner_id", ownerId);
        sc.put("project_id", projectId);
        sc.put("secure_keystore_reference", ksFile.getAbsolutePath());
        sc.put("key_alias", keyAlias);
        sc.put("subject_dn", certInfo.optString("subject_dn", dname));
        sc.put("sha256_fingerprint", certInfo.optString("sha256_fingerprint", ""));
        sc.put("created_at", System.currentTimeMillis());
        mDb.upsertSigningConfig(sc);
        return sc;
    }

    @NonNull
    public JSONObject uploadKeystore(@NonNull String ownerId, @NonNull String projectId,
                                     @NonNull String fileName, @NonNull byte[] keystoreBytes,
                                     @NonNull String keyAlias, @NonNull String storePassword,
                                     @NonNull String keyPassword) throws Exception {
        File projectKeyDir = new File(mPrivateKeysRoot, sanitize(ownerId) + "/" + sanitize(projectId));
        if (!projectKeyDir.exists() && !projectKeyDir.mkdirs()) {
            throw new IOException("Cannot create isolated keystore directory");
        }
        String id = "ks_" + UUID.randomUUID().toString().substring(0, 10);
        String ext = fileName.toLowerCase(Locale.US).endsWith(".jks") ? ".jks" : ".p12";
        File ksFile = new File(projectKeyDir, id + ext);
        try (FileOutputStream fos = new FileOutputStream(ksFile)) {
            fos.write(keystoreBytes);
            fos.flush();
        }

        JSONObject certInfo = inspectKeystoreCertificate(ksFile, keyAlias, storePassword);
        if (!certInfo.optBoolean("valid", false)) {
            //noinspection ResultOfMethodCallIgnored
            ksFile.delete();
            throw new IllegalArgumentException("Keystore verification failed: " + certInfo.optString("error", "Invalid keystore or password"));
        }

        File credFile = new File(projectKeyDir, id + ".cred");
        JSONObject creds = new JSONObject();
        creds.put("store_pass", storePassword);
        creds.put("key_pass", keyPassword);
        GlobalResourceCacheManager.writeAtomicText(credFile, creds.toString());
        //noinspection ResultOfMethodCallIgnored
        credFile.setReadable(false, false);
        //noinspection ResultOfMethodCallIgnored
        credFile.setReadable(true, true);

        JSONObject sc = new JSONObject();
        sc.put("id", id);
        sc.put("owner_id", ownerId);
        sc.put("project_id", projectId);
        sc.put("secure_keystore_reference", ksFile.getAbsolutePath());
        sc.put("key_alias", certInfo.optString("alias", keyAlias));
        sc.put("subject_dn", certInfo.optString("subject_dn", ""));
        sc.put("sha256_fingerprint", certInfo.optString("sha256_fingerprint", ""));
        sc.put("created_at", System.currentTimeMillis());
        mDb.upsertSigningConfig(sc);
        return sc;
    }

    @NonNull
    public JSONObject inspectKeystoreCertificate(@NonNull File ksFile, @Nullable String alias, @NonNull String storePassword) {
        JSONObject out = new JSONObject();
        try {
            KeyStore ks = KeyStore.getInstance(ksFile.getName().endsWith(".jks") ? "JKS" : "PKCS12");
            try (FileInputStream fis = new FileInputStream(ksFile)) {
                ks.load(fis, storePassword.toCharArray());
            }
            String chosenAlias = alias;
            if (chosenAlias == null || chosenAlias.isEmpty() || !ks.containsAlias(chosenAlias)) {
                Enumeration<String> en = ks.aliases();
                if (en.hasMoreElements()) chosenAlias = en.nextElement();
            }
            Certificate cert = chosenAlias != null ? ks.getCertificate(chosenAlias) : null;
            if (cert == null) {
                out.put("valid", false);
                out.put("error", "No certificate found for alias");
                return out;
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(cert.getEncoded());
            StringBuilder fp = new StringBuilder();
            for (int i = 0; i < dig.length; i++) {
                if (i > 0) fp.append(':');
                fp.append(String.format(Locale.US, "%02X", dig[i] & 0xff));
            }
            out.put("valid", true);
            out.put("alias", chosenAlias);
            out.put("sha256_fingerprint", fp.toString());
            if (cert instanceof X509Certificate) {
                X509Certificate x = (X509Certificate) cert;
                out.put("subject_dn", x.getSubjectX500Principal().getName());
                out.put("issuer_dn", x.getIssuerX500Principal().getName());
                out.put("not_after", x.getNotAfter().getTime());
            }
        } catch (Exception e) {
            try {
                out.put("valid", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    @NonNull
    public File signReleaseArtifact(@NonNull String ownerId, @NonNull String projectId,
                                    @NonNull File unsignedArtifact, @NonNull String outputFormat) throws Exception {
        JSONObject sc = mDb.getSigningConfigForProject(projectId, ownerId);
        if (sc == null) {
            throw new IllegalStateException("No release signing keystore configured for this project. Configure one in Keystores and Signing.");
        }
        String ksId = sc.optString("id");
        File ksFile = new File(sc.optString("secure_keystore_reference"));
        File credFile = new File(ksFile.getParentFile(), ksId + ".cred");
        if (!ksFile.isFile() || !credFile.isFile()) {
            throw new IOException("Configured keystore or isolated credential file is missing");
        }
        JSONObject creds = new JSONObject(BuildRequirementDetector.readFileQuietly(credFile));
        String storePass = creds.optString("store_pass");
        String keyPass = creds.optString("key_pass");
        String alias = sc.optString("key_alias");

        if ("aab".equalsIgnoreCase(outputFormat)) {
            String jarsigner = findToolBinary("jarsigner");
            ProcessBuilder pb = new ProcessBuilder(
                jarsigner, "-sigalg", "SHA256withRSA", "-digestalg", "SHA-256",
                "-keystore", ksFile.getAbsolutePath(),
                "-storepass:env", "APKBUILDER_KS_PASS", "-keypass:env", "APKBUILDER_KEY_PASS",
                unsignedArtifact.getAbsolutePath(), alias
            );
            pb.redirectErrorStream(true);
            pb.environment().put("APKBUILDER_KS_PASS", storePass);
            pb.environment().put("APKBUILDER_KEY_PASS", keyPass);
            Process p = pb.start();
            String out = readProcessOutput(p);
            if (p.waitFor() != 0) throw new IOException("AAB signing failed: " + redactSecrets(out, storePass, keyPass));
            return unsignedArtifact;
        }

        File aligned = new File(unsignedArtifact.getParentFile(), unsignedArtifact.getName().replace(".apk", "-aligned.apk"));
        File signed = new File(unsignedArtifact.getParentFile(), unsignedArtifact.getName().replace(".apk", "-signed.apk"));
        ProcessBuilder zpb = new ProcessBuilder(findToolBinary("zipalign"), "-f", "-p", "4",
            unsignedArtifact.getAbsolutePath(), aligned.getAbsolutePath());
        zpb.redirectErrorStream(true);
        Process zp = zpb.start();
        String zout = readProcessOutput(zp);
        if (zp.waitFor() != 0 || !aligned.isFile()) throw new IOException("zipalign failed: " + zout);

        ProcessBuilder spb = new ProcessBuilder(
            findToolBinary("apksigner"), "sign", "--ks", ksFile.getAbsolutePath(),
            "--ks-key-alias", alias, "--ks-pass", "env:APKBUILDER_KS_PASS",
            "--key-pass", "env:APKBUILDER_KEY_PASS", "--out", signed.getAbsolutePath(), aligned.getAbsolutePath()
        );
        spb.redirectErrorStream(true);
        spb.environment().put("APKBUILDER_KS_PASS", storePass);
        spb.environment().put("APKBUILDER_KEY_PASS", keyPass);
        Process sp = spb.start();
        String sout = readProcessOutput(sp);
        if (sp.waitFor() != 0 || !signed.isFile()) {
            throw new IOException("apksigner sign failed: " + redactSecrets(sout, storePass, keyPass));
        }
        return signed;
    }

    @NonNull
    public JSONObject analyzeArtifact(@NonNull File artifactFile, @NonNull String artifactType) throws Exception {
        if (!artifactFile.isFile() || artifactFile.length() == 0) {
            throw new IOException("Artifact file missing or empty: " + artifactFile.getAbsolutePath());
        }
        int entryCount;
        boolean hasManifest;
        boolean hasDexOrBundle;
        try (ZipFile zf = new ZipFile(artifactFile)) {
            entryCount = zf.size();
            hasManifest = zf.getEntry("AndroidManifest.xml") != null || zf.getEntry("base/manifest/AndroidManifest.xml") != null;
            hasDexOrBundle = zf.getEntry("classes.dex") != null || zf.getEntry("BundleConfig.pb") != null;
        }

        String sha256 = GlobalResourceCacheManager.computeFileSha256(artifactFile);
        JSONObject meta = new JSONObject();
        meta.put("file_name", artifactFile.getName());
        meta.put("artifact_type", artifactType);
        meta.put("file_size", artifactFile.length());
        meta.put("sha256", sha256);
        meta.put("zip_entries", entryCount);
        meta.put("has_manifest", hasManifest);
        meta.put("has_dex_or_bundle", hasDexOrBundle);
        meta.put("verified_structure", hasManifest);

        JSONArray permsArr = new JSONArray();
        String pkgName = "";
        String appName = "";
        String versionName = "";
        long versionCode = 0L;
        int minSdk = 0;
        int targetSdk = 0;
        String certSha256 = "";

        if ("apk".equalsIgnoreCase(artifactType)) {
            try {
                PackageManager pm = mContext.getPackageManager();
                int flags = PackageManager.GET_PERMISSIONS
                    | (Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES);
                PackageInfo pi = pm.getPackageArchiveInfo(artifactFile.getAbsolutePath(), flags);
                if (pi != null) {
                    pkgName = pi.packageName != null ? pi.packageName : "";
                    versionName = pi.versionName != null ? pi.versionName : "";
                    versionCode = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
                    if (pi.applicationInfo != null) {
                        pi.applicationInfo.sourceDir = artifactFile.getAbsolutePath();
                        pi.applicationInfo.publicSourceDir = artifactFile.getAbsolutePath();
                        CharSequence lbl = pi.applicationInfo.loadLabel(pm);
                        appName = lbl != null ? lbl.toString() : pkgName;
                        minSdk = pi.applicationInfo.minSdkVersion;
                        targetSdk = pi.applicationInfo.targetSdkVersion;
                    }
                    if (pi.requestedPermissions != null) {
                        for (String perm : pi.requestedPermissions) permsArr.put(perm);
                    }
                    Signature[] sigs = (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null)
                        ? pi.signingInfo.getApkContentsSigners() : pi.signatures;
                    if (sigs != null && sigs.length > 0) {
                        MessageDigest md = MessageDigest.getInstance("SHA-256");
                        byte[] dig = md.digest(sigs[0].toByteArray());
                        StringBuilder fp = new StringBuilder();
                        for (int i = 0; i < dig.length; i++) {
                            if (i > 0) fp.append(':');
                            fp.append(String.format(Locale.US, "%02X", dig[i] & 0xff));
                        }
                        certSha256 = fp.toString();
                    }
                }
            } catch (Exception ignored) {
            }
        }

        meta.put("package_name", pkgName);
        meta.put("app_name", appName);
        meta.put("version_name", versionName);
        meta.put("version_code", versionCode);
        meta.put("min_sdk", minSdk);
        meta.put("target_sdk", targetSdk);
        meta.put("requested_permissions", permsArr);
        meta.put("signing_certificate_sha256", certSha256);
        meta.put("is_signed", !certSha256.isEmpty());
        return meta;
    }

    @NonNull
    private static String findToolBinary(@NonNull String toolName) {
        File[] candidates = new File[] {
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin/" + toolName),
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "lib/jvm/java-17-openjdk/bin/" + toolName),
            new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "lib/jvm/java-21-openjdk/bin/" + toolName)
        };
        for (File f : candidates) {
            if (f.isFile()) return f.getAbsolutePath();
        }
        return toolName;
    }

    @NonNull
    private static String readProcessOutput(@NonNull Process p) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    @NonNull
    private static String redactSecrets(@NonNull String text, String... secrets) {
        String out = text;
        for (String s : secrets) {
            if (s != null && !s.isEmpty()) out = out.replace(s, "***REDACTED***");
        }
        return out;
    }

    @NonNull private static String sanitize(@NonNull String s) { return s.replaceAll("[^A-Za-z0-9._-]", "_"); }
    @NonNull private static String sanitizeDn(@NonNull String s) {
        String clean = s.replaceAll("[,=+<>#;\"\\\\]", " ").trim();
        return clean.isEmpty() ? "AndroidDeveloper" : clean;
    }
}
